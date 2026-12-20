package pl.tradeengine.adapter.inbound.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.pricealert.PriceAlertMessages;
import pl.tradeengine.application.service.pricealert.PriceAlertService;
import pl.tradeengine.application.service.pricealert.PriceAlertService.CancelResult;
import pl.tradeengine.application.service.pricealert.PriceAlertService.CreateResult;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Created;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Komendy alertów cenowych:
 * <ul>
 *     <li>{@code /alert <rynek> <cena> [notatka]} — np. {@code /alert btc 45123 dobijamy h1 fvg};</li>
 *     <li>{@code /alert <rynek>/<rynek> <ratio> [notatka]} — np. {@code /alert tao/btc 0.0035 wybicie};</li>
 *     <li>{@code /alerts} — aktywne alerty z numerami;</li>
 *     <li>{@code /del <numer> [numer…]} — anuluje, np. {@code /del 12} albo {@code /del 12 14}.</li>
 * </ul>
 *
 * <p>Wielkość liter i dopisek {@code @NazwaBota} (wysyłany przez Telegram w grupach) są pomijane.
 *
 * <p><b>Przyciski.</b> Potwierdzenie {@code /alert} ma pod sobą „❌ Anuluj #N”, a lista
 * {@code /alerts} — przycisk pod każdym alertem. Stuknięcie anuluje tak samo jak {@code /del} i
 * zmienia wiadomość, pod którą był przycisk: potwierdzenie staje się „anulowany” bez przycisku,
 * lista odświeża się bez usuniętego. Przycisk alertu, który już odpalił albo był anulowany, też
 * znika — odpowiedź mówi, co się z nim stało.
 *
 * <p>Cena przyjmuje kropkę albo przecinek jako separator dziesiętny ({@code 45123.5},
 * {@code 45123,5}) i spacje między tysiącami ({@code 45 123}): po pierwszej grupie 1–3 cyfr każde
 * następne słowo z dokładnie trzech cyfr (z ewentualną częścią dziesiętną na końcu) należy do
 * ceny. Przecinek jest zawsze dziesiętny — {@code 45,123} to 45.123; takie pomyłki łapie
 * {@link PriceAlertService} (poziom ponad 10× od ceny), a potwierdzenie i tak pokazuje, co
 * zrozumiano. Liczba miejsc po przecinku nie jest ograniczona poza skalą kolumny (18).
 */
public class PriceAlertCommands implements TelegramCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(PriceAlertCommands.class);

    static final int MAX_NOTE_LENGTH = 500;
    static final int MAX_SCALE = 18;

    /** Najwięcej numerów w jednym {@code /del} — żeby odpowiedź na pewno zmieściła się w wiadomości. */
    static final int MAX_DELETE_IDS = 20;

    static final String USAGE = """
            Użycie: /alert <rynek> <cena> [notatka]
            np. /alert btc 45123 dobijamy h1 fvg
            ratio dwóch rynków: /alert tao/btc 0.0035 wybicie""";

    static final String DELETE_USAGE = """
            Użycie: /del <numer> [numer…]
            np. /del 12 — numery pokazuje /alerts""";

    /** Przycisk pod potwierdzeniem: anuluj i zamień potwierdzenie na „anulowany”. */
    static final String CANCEL_FROM_CONFIRMATION = "pa:del:";
    /** Przycisk na liście: anuluj i odśwież listę. */
    static final String CANCEL_FROM_LIST = "pa:list-del:";
    private static final String OWN_PREFIX = "pa:";

    private static final Pattern ALERT_ID = Pattern.compile("^#?(\\d{1,18})$");
    private static final Pattern NUMBER = Pattern.compile("^\\d+([.,]\\d+)?$");
    private static final Pattern FIRST_GROUP = Pattern.compile("^\\d{1,3}$");
    private static final Pattern NEXT_GROUP = Pattern.compile("^\\d{3}$");
    private static final Pattern LAST_GROUP = Pattern.compile("^\\d{3}([.,]\\d+)?$");

    private final PriceAlertService service;

    public PriceAlertCommands(PriceAlertService service) {
        this.service = service;
    }

    @Override
    public Optional<BotReply> handle(String text) {
        List<String> words = Arrays.stream(text.trim().split("\\s+")).toList();
        return switch (command(words.get(0))) {
            case "/alert" -> Optional.of(create(words));
            case "/alerts" -> Optional.of(list());
            case "/del" -> Optional.of(BotReply.text(delete(words)));
            default -> Optional.empty();
        };
    }

    @Override
    public Optional<CallbackAnswer> handleCallback(String data) {
        if (!data.startsWith(OWN_PREFIX)) {
            return Optional.empty();
        }
        boolean fromList = data.startsWith(CANCEL_FROM_LIST);
        String idText = fromList ? data.substring(CANCEL_FROM_LIST.length())
                : data.startsWith(CANCEL_FROM_CONFIRMATION) ? data.substring(CANCEL_FROM_CONFIRMATION.length())
                : "";
        var matcher = ALERT_ID.matcher(idText);
        if (!matcher.matches()) {
            log.warn("Nieznany przycisk alertow cenowych: {}", data);
            return Optional.of(new CallbackAnswer("Nieznany przycisk", Optional.empty()));
        }
        long id = Long.parseLong(matcher.group(1));
        CancelResult result;
        try {
            result = service.cancel(id);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie anulowac alertu cenowego #{}: {}", id, e.toString(), e);
            // Bez edycji: przycisk zostaje, można stuknąć jeszcze raz.
            return Optional.of(new CallbackAnswer("Błąd anulowania #" + id + " — szczegóły w logu", Optional.empty()));
        }
        String toast = PriceAlertMessages.cancelledToast(result);
        BotReply edit = fromList ? list() : BotReply.text(PriceAlertMessages.cancelled(result));
        return Optional.of(new CallbackAnswer(toast, Optional.of(edit)));
    }

    /** Nazwa komendy małymi literami, bez {@code @NazwaBota}. */
    private static String command(String word) {
        int at = word.indexOf('@');
        return (at >= 0 ? word.substring(0, at) : word).toLowerCase(Locale.ROOT);
    }

    private BotReply create(List<String> words) {
        String refused = refusal(words);
        if (refused != null) {
            return BotReply.text(refused);
        }
        Parsed parsed = parsePrice(words, 2).orElseThrow();
        String note = String.join(" ", words.subList(parsed.nextWord(), words.size()));
        CreateResult result;
        try {
            result = service.create(words.get(1), parsed.price().stripTrailingZeros(), note);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie utworzyc alertu cenowego: {}", e.toString(), e);
            return BotReply.text("❌ Błąd zapisu alertu — nic nie ustawiono. Szczegóły w logu.");
        }
        String text = PriceAlertMessages.reply(result);
        if (result instanceof Created created) {
            long id = created.alert().id();
            return new BotReply(text, List.of(new BotReply.Button("❌ Anuluj #" + id, CANCEL_FROM_CONFIRMATION + id)));
        }
        return BotReply.text(text);
    }

    /** Powód odrzucenia {@code /alert} przed zapytaniem serwisu, albo {@code null}, gdy zapis jest poprawny. */
    private static String refusal(List<String> words) {
        if (words.size() < 3) {
            return USAGE;
        }
        Optional<Parsed> parsed = parsePrice(words, 2);
        if (parsed.isEmpty()) {
            return "⚠️ Nie rozumiem ceny „" + words.get(2) + "”.\n" + USAGE;
        }
        BigDecimal price = parsed.get().price();
        if (price.signum() <= 0) {
            return "⚠️ Cena musi być większa od zera.";
        }
        if (price.stripTrailingZeros().scale() > MAX_SCALE) {
            return "⚠️ Najwyżej " + MAX_SCALE + " miejsc po przecinku.";
        }
        String note = String.join(" ", words.subList(parsed.get().nextWord(), words.size()));
        if (note.length() > MAX_NOTE_LENGTH) {
            return "⚠️ Notatka ma " + note.length() + " znaków, najwyżej " + MAX_NOTE_LENGTH + ".";
        }
        return null;
    }

    /** Lista z przyciskiem pod każdym alertem, który się w niej zmieścił. */
    private BotReply list() {
        try {
            PriceAlertMessages.AlertList list = PriceAlertMessages.list(service.active());
            List<BotReply.Button> buttons = list.shown().stream()
                    .map(active -> new BotReply.Button("❌ " + PriceAlertMessages.shortLabel(active),
                            CANCEL_FROM_LIST + active.alert().id()))
                    .toList();
            return new BotReply(list.text(), buttons);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie wypisac alertow cenowych: {}", e.toString(), e);
            return BotReply.text("❌ Błąd odczytu alertów — szczegóły w logu.");
        }
    }

    /**
     * Każdy numer osobno, z osobną odpowiedzią: błąd przy jednym nie cofa ani nie zatrzymuje
     * pozostałych. Zły zapis któregokolwiek numeru — nic nie jest anulowane.
     */
    private String delete(List<String> words) {
        List<Long> ids = new ArrayList<>();
        for (String word : words.subList(1, words.size())) {
            var matcher = ALERT_ID.matcher(word);
            if (!matcher.matches()) {
                return "⚠️ Nie rozumiem numeru „" + word + "”.\n" + DELETE_USAGE;
            }
            ids.add(Long.parseLong(matcher.group(1)));
        }
        if (ids.isEmpty()) {
            return DELETE_USAGE;
        }
        if (ids.size() > MAX_DELETE_IDS) {
            return "⚠️ Najwyżej " + MAX_DELETE_IDS + " numerów naraz.";
        }
        List<String> replies = new ArrayList<>();
        for (long id : ids.stream().distinct().toList()) {
            try {
                CancelResult result = service.cancel(id);
                replies.add(PriceAlertMessages.cancelled(result));
            } catch (RuntimeException e) {
                log.error("Nie udalo sie anulowac alertu cenowego #{}: {}", id, e.toString(), e);
                replies.add("❌ #" + id + ": błąd anulowania — szczegóły w logu.");
            }
        }
        return String.join("\n", replies);
    }

    record Parsed(BigDecimal price, int nextWord) {
    }

    /** Cena od słowa {@code from}; {@code nextWord} — pierwsze słowo notatki. */
    static Optional<Parsed> parsePrice(List<String> words, int from) {
        String first = words.get(from);
        if (FIRST_GROUP.matcher(first).matches()) {
            StringBuilder digits = new StringBuilder(first);
            int next = from + 1;
            while (next < words.size() && NEXT_GROUP.matcher(words.get(next)).matches()) {
                digits.append(words.get(next++));
            }
            if (next < words.size() && LAST_GROUP.matcher(words.get(next)).matches()
                    && !NEXT_GROUP.matcher(words.get(next)).matches()) {
                digits.append(words.get(next++));
            }
            return Optional.of(new Parsed(number(digits.toString()), next));
        }
        if (!NUMBER.matcher(first).matches()) {
            return Optional.empty();
        }
        return Optional.of(new Parsed(number(first), from + 1));
    }

    private static BigDecimal number(String text) {
        return new BigDecimal(text.replace(",", "."));
    }
}
