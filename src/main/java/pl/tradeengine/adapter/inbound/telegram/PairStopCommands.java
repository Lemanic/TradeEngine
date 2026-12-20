package pl.tradeengine.adapter.inbound.telegram;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.pairstop.PairStopMessages;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.application.service.pairstop.PairStopService.CancelResult;
import pl.tradeengine.application.service.pairstop.PairStopService.Created;
import pl.tradeengine.application.service.pairstop.PairStopService.Moved;
import pl.tradeengine.application.service.pairstop.PairStopService.SetResult;
import pl.tradeengine.application.service.pairstop.PairStopService.Status;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Jedna komenda SL na parze:
 * <ul>
 *     <li>{@code /sl -10} — brak stopu: zakłada na −10 $; stop jest: przesuwa na −10 $;</li>
 *     <li>{@code /sl +0.5}, {@code /sl 0} — to samo w zysku / na zerze;</li>
 *     <li>{@code /sl be} — break-even, czyli poziom 0 $;</li>
 *     <li>{@code /sl} — stan: wynik, poziom, nogi, ratio;</li>
 *     <li>{@code /sl off} — usuwa stop.</li>
 * </ul>
 *
 * <p><b>Liczba to zawsze poziom ze znakiem.</b> {@code /sl 10} jest odrzucane z podpowiedzią — inaczej
 * „10” znaczyłoby raz −10, raz +10. Przecinek i kropka jako separator dziesiętny.
 *
 * <p>Przyciski pod odpowiedziami: „🔒 BE” i „❌ Anuluj”; stuknięcie działa jak {@code /sl be} /
 * {@code /sl off} i zmienia wiadomość, pod którą był przycisk.
 */
public class PairStopCommands implements TelegramCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(PairStopCommands.class);

    static final String USAGE = """
            Użycie: /sl -10 — stop na stracie 10 $ (zakłada albo przesuwa)
            /sl +0.5 — stop w zysku · /sl be — na zero
            /sl — stan · /sl off — usuń""";

    static final String BREAK_EVEN = "ps:be";
    static final String CANCEL = "ps:off";
    private static final String OWN_PREFIX = "ps:";

    /** Najwyżej tyle dolarów w poziomie — dalej to literówka, nie stop na parze. */
    static final BigDecimal MAX_ABS_LEVEL = new BigDecimal("1000000");

    private static final Pattern SIGNED = Pattern.compile("^[+\\-−]\\d+([.,]\\d{1,2})?$");
    private static final Pattern UNSIGNED = Pattern.compile("^\\d+([.,]\\d+)?$");

    private static final List<BotReply.Button> BUTTONS = List.of(
            new BotReply.Button("🔒 BE", BREAK_EVEN),
            new BotReply.Button("❌ Anuluj", CANCEL));

    private final PairStopService service;

    public PairStopCommands(PairStopService service) {
        this.service = service;
    }

    @Override
    public Optional<BotReply> handle(String text) {
        List<String> words = Arrays.stream(text.trim().split("\\s+")).toList();
        if (!"/sl".equals(command(words.get(0)))) {
            return Optional.empty();
        }
        if (words.size() == 1) {
            return Optional.of(status());
        }
        if (words.size() > 2) {
            return Optional.of(BotReply.text(USAGE));
        }
        String argument = words.get(1).toLowerCase(Locale.ROOT);
        return Optional.of(switch (argument) {
            case "be" -> set(BigDecimal.ZERO);
            case "off" -> BotReply.text(cancel().map(PairStopMessages::reply)
                    .orElse("❌ Błąd usuwania SL pary — szczegóły w logu."));
            default -> parseLevel(argument);
        });
    }

    @Override
    public Optional<CallbackAnswer> handleCallback(String data) {
        if (!data.startsWith(OWN_PREFIX)) {
            return Optional.empty();
        }
        return switch (data) {
            case BREAK_EVEN -> {
                BotReply reply = set(BigDecimal.ZERO);
                yield Optional.of(new CallbackAnswer("SL pary: break-even", Optional.of(reply)));
            }
            case CANCEL -> {
                Optional<CancelResult> result = cancel();
                yield Optional.of(result
                        .map(cancelled -> new CallbackAnswer(PairStopMessages.toast(cancelled),
                                Optional.of(BotReply.text(PairStopMessages.reply(cancelled)))))
                        // Bez edycji: przycisk zostaje, można stuknąć jeszcze raz.
                        .orElse(new CallbackAnswer("Błąd usuwania — szczegóły w logu", Optional.empty())));
            }
            default -> {
                log.warn("Nieznany przycisk SL pary: {}", data);
                yield Optional.of(new CallbackAnswer("Nieznany przycisk", Optional.empty()));
            }
        };
    }

    private BotReply parseLevel(String argument) {
        if (UNSIGNED.matcher(argument).matches()) {
            return BotReply.text("⚠️ Podaj znak: /sl -" + argument + " = stop na stracie " + argument
                    + " $, /sl +" + argument + " = stop w zysku.");
        }
        if (!SIGNED.matcher(argument).matches()) {
            return BotReply.text("⚠️ Nie rozumiem „" + argument + "”.\n" + USAGE);
        }
        BigDecimal level = new BigDecimal(argument.replace('−', '-').replace(',', '.'));
        if (level.abs().compareTo(MAX_ABS_LEVEL) > 0) {
            return BotReply.text("⚠️ Poziom " + argument + " $ wygląda na literówkę.");
        }
        return set(level);
    }

    private BotReply set(BigDecimal level) {
        SetResult result;
        try {
            result = service.set(level);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie ustawic SL pary: {}", e.toString(), e);
            return BotReply.text("❌ Nie mogę odczytać pozycji subkonta albo zapisać stopu — nic nie zmieniono. "
                    + "Szczegóły w logu.");
        }
        String text = PairStopMessages.reply(result);
        boolean active = result instanceof Created || result instanceof Moved;
        return active ? new BotReply(text, BUTTONS) : BotReply.text(text);
    }

    private Optional<CancelResult> cancel() {
        try {
            return Optional.of(service.cancel());
        } catch (RuntimeException e) {
            log.error("Nie udalo sie usunac SL pary: {}", e.toString(), e);
            return Optional.empty();
        }
    }

    private BotReply status() {
        Status status;
        try {
            status = service.status();
        } catch (RuntimeException e) {
            log.error("Nie udalo sie odczytac stanu SL pary: {}", e.toString(), e);
            return BotReply.text("❌ Nie mogę odczytać pozycji subkonta — szczegóły w logu.");
        }
        String text = PairStopMessages.status(status);
        return status.stop().isPresent() ? new BotReply(text, BUTTONS) : BotReply.text(text);
    }

    /** Nazwa komendy małymi literami, bez {@code @NazwaBota}. */
    private static String command(String word) {
        int at = word.indexOf('@');
        return (at >= 0 ? word.substring(0, at) : word).toLowerCase(Locale.ROOT);
    }
}
