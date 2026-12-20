package pl.tradeengine.application.service.pricealert;

import pl.tradeengine.application.service.pricealert.PriceAlertService.ActiveAlert;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyCancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyThere;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyTriggered;
import pl.tradeengine.application.service.pricealert.PriceAlertService.CancelResult;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Cancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Created;
import pl.tradeengine.application.service.pricealert.PriceAlertService.CreateResult;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Implausible;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NoPrice;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NotFound;
import pl.tradeengine.application.service.pricealert.PriceAlertService.SameMarket;
import pl.tradeengine.application.service.pricealert.PriceAlertService.UnknownMarket;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.util.PriceFormatter;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Teksty wiadomości alertów cenowych. Ceny idą bez zaokrąglania ({@link PriceFormatter}) — PEPE
 * kosztuje ~0.000004, a BTC ma znaczące dziesiąte części; każde stałe zaokrąglenie popsułoby jedno
 * z dwóch. Czasy w UTC, jak w alertach o filach.
 */
public final class PriceAlertMessages {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);
    private static final Duration FRESH = Duration.ofMinutes(1);

    /**
     * Telegram przyjmuje do 4096 znaków w wiadomości. Lista kończy się wcześniej, z dopiskiem, ile
     * pozycji się nie zmieściło — ucięta w połowie wiadomość nie poszłaby wcale.
     */
    static final int MAX_MESSAGE_LENGTH = 4000;
    /** Notatka na liście skracana do tylu znaków; pełna jest w potwierdzeniu i w alercie. */
    static final int LIST_NOTE_LENGTH = 60;

    /** Ratio to wynik dzielenia (16 cyfr) — w wiadomości tyle cyfr znaczących wystarczy. */
    private static final MathContext SHOWN_RATIO = new MathContext(6);

    private PriceAlertMessages() {
    }

    /** Ratio zaokrąglone do pokazania; porównania z poziomem idą na dokładnej wartości. */
    static BigDecimal roundRatio(BigDecimal ratio) {
        return ratio.round(SHOWN_RATIO);
    }

    /** Bieżąca cena albo ratio do wiadomości: ceny bez zaokrąglania, ratio zaokrąglone. */
    private static String current(PriceAlert alert, BigDecimal price) {
        return PriceFormatter.format(alert.isRatio() ? roundRatio(price) : price);
    }

    public static String reply(CreateResult result) {
        return switch (result) {
            case Created created -> created(created);
            case UnknownMarket unknown -> "❓ Nie znam rynku „" + unknown.input() + "”.\nZnane: "
                    + String.join(", ", unknown.known());
            case SameMarket same -> "⚠️ Ratio " + same.marketName() + " do samego siebie to zawsze 1 — alert nie zapisany.";
            case NoPrice noPrice -> "⚠️ Brak świeżej ceny " + noPrice.marketName()
                    + " — alert nie zapisany, bo nie da się ustalić kierunku. Spróbuj za chwilę.";
            case AlreadyThere there -> "ℹ️ " + there.marketName() + " stoi dokładnie na "
                    + PriceFormatter.format(there.price()) + " — alert nie zapisany.";
            case Implausible implausible -> "⚠️ " + implausible.marketName() + ": poziom "
                    + PriceFormatter.format(implausible.target()) + " jest ponad 10× od ceny "
                    + PriceFormatter.format(implausible.price()) + " — literówka? Alert nie zapisany.";
        };
    }

    /** Treść listy i alerty, które się w niej zmieściły — tylko pod nimi mają być przyciski. */
    public record AlertList(String text, List<ActiveAlert> shown) {
    }

    public static AlertList list(List<ActiveAlert> alerts) {
        if (alerts.isEmpty()) {
            return new AlertList("Brak aktywnych alertów.", List.of());
        }
        StringBuilder message = new StringBuilder("Aktywne alerty (").append(alerts.size()).append("):");
        for (int i = 0; i < alerts.size(); i++) {
            String line = "\n" + listLine(alerts.get(i));
            String rest = "\n… i jeszcze " + (alerts.size() - i);
            if (message.length() + line.length() + rest.length() > MAX_MESSAGE_LENGTH) {
                return new AlertList(message.append(rest).toString(), List.copyOf(alerts.subList(0, i)));
            }
            message.append(line);
        }
        return new AlertList(message.append("\nUsuń: /del <numer> albo przyciskiem").toString(), List.copyOf(alerts));
    }

    /** Krótki opis alertu na przycisk: {@code #12 BTC ↓ 45123}. */
    public static String shortLabel(ActiveAlert active) {
        PriceAlert alert = active.alert();
        return "#" + alert.id() + " " + active.marketName() + " " + alert.direction().arrow() + " "
                + PriceFormatter.format(alert.target());
    }

    /** Komunikat na chwilę po stuknięciu w przycisk anulowania — jedna linijka, bez szczegółów. */
    public static String cancelledToast(CancelResult result) {
        return switch (result) {
            case Cancelled cancelled -> "Anulowano #" + cancelled.alert().id();
            case NotFound notFound -> "Nie ma alertu #" + notFound.id();
            case AlreadyTriggered triggered -> "#" + triggered.id() + " już odpalił";
            case AlreadyCancelled already -> "#" + already.id() + " był już anulowany";
        };
    }

    private static String listLine(ActiveAlert active) {
        PriceAlert alert = active.alert();
        StringBuilder line = new StringBuilder("#").append(alert.id()).append(' ').append(active.marketName())
                .append(' ').append(alert.direction().arrow()).append(' ').append(PriceFormatter.format(alert.target()));
        active.currentPrice().ifPresent(price -> {
            line.append(" (");
            if (alert.isRatio()) {
                // Ceny BTC nikt nie musi podpowiadać, a bieżącego ratio nie widać nigdzie indziej.
                line.append("teraz ").append(current(alert, price)).append(", ");
            }
            line.append(distance(alert.target(), price)).append(')');
        });
        if (!alert.note().isBlank()) {
            String note = alert.note().length() > LIST_NOTE_LENGTH
                    ? alert.note().substring(0, LIST_NOTE_LENGTH) + "…"
                    : alert.note();
            line.append(" „").append(note).append('”');
        }
        return line.toString();
    }

    public static String cancelled(CancelResult result) {
        return switch (result) {
            case Cancelled cancelled -> {
                PriceAlert alert = cancelled.alert();
                StringBuilder message = new StringBuilder("🚫 Alert #").append(alert.id()).append(" anulowany — ")
                        .append(cancelled.marketName()).append(' ').append(alert.direction().arrow()).append(' ')
                        .append(PriceFormatter.format(alert.target()));
                if (!alert.note().isBlank()) {
                    message.append(" „").append(alert.note()).append('”');
                }
                yield message.toString();
            }
            case NotFound notFound -> "❓ Nie ma alertu #" + notFound.id() + ".";
            case AlreadyTriggered triggered -> "ℹ️ Alert #" + triggered.id() + " już odpalił ("
                    + TIME.format(triggered.at()) + " UTC).";
            case AlreadyCancelled already -> "ℹ️ Alert #" + already.id() + " był już anulowany.";
        };
    }

    private static String created(Created created) {
        PriceAlert alert = created.alert();
        StringBuilder message = new StringBuilder("🔔 Alert #").append(alert.id()).append(" ustawiony\n")
                .append(created.marketName()).append(' ').append(alert.direction().arrow()).append(' ')
                .append(PriceFormatter.format(alert.target()))
                .append(" (teraz ").append(current(alert, alert.referencePrice()))
                .append(", ").append(distance(alert.target(), alert.referencePrice()));
        if (created.priceAge().compareTo(FRESH) > 0) {
            message.append(", cena sprzed ").append(created.priceAge().toMinutes()).append(" min");
        }
        message.append(')');
        appendNote(message, alert);
        return message.toString();
    }

    /**
     * @param lateCandle otwarcie świecy, w której cena dotknęła poziomu, gdy wykryto to dopiero
     *                   z historii (przerwa w strumieniu, restart); {@code null}, gdy na bieżąco
     */
    public static String triggered(PriceAlert alert, String marketName, BigDecimal price, Instant now,
                                   Instant lateCandle) {
        StringBuilder message = new StringBuilder("🎯 ").append(marketName).append(" dotknął ")
                .append(PriceFormatter.format(alert.target())).append(' ').append(alert.direction().arrow());
        appendNote(message, alert);
        message.append(alert.isRatio() ? "\nratio: " : "\ncena: ").append(current(alert, price))
                .append(" · ustawiony ").append(ago(Duration.between(alert.createdAt(), now)));
        if (lateCandle != null) {
            message.append("\n⚠️ wykryte z opóźnieniem — świeca ").append(TIME.format(lateCandle)).append(" UTC");
        }
        return message.toString();
    }

    private static void appendNote(StringBuilder message, PriceAlert alert) {
        if (!alert.note().isBlank()) {
            message.append("\n„").append(alert.note()).append('”');
        }
    }

    /** Odległość poziomu od ceny w procentach, ze znakiem i polskim przecinkiem: {@code -3,73%}. */
    static String distance(BigDecimal target, BigDecimal price) {
        BigDecimal pct = target.subtract(price).divide(price, MathContext.DECIMAL64).movePointRight(2);
        return String.format(Locale.ROOT, "%+.2f%%", pct).replace('.', ',');
    }

    static String ago(Duration elapsed) {
        if (elapsed.toDays() >= 1) {
            return elapsed.toDays() + " d temu";
        }
        if (elapsed.toHours() >= 1) {
            return elapsed.toHours() + " h temu";
        }
        return Math.max(1, elapsed.toMinutes()) + " min temu";
    }
}
