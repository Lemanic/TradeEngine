package pl.tradeengine.application.service.pairstop;

import pl.tradeengine.application.service.pairstop.PairStopService.CancelResult;
import pl.tradeengine.application.service.pairstop.PairStopService.Cancelled;
import pl.tradeengine.application.service.pairstop.PairStopService.Created;
import pl.tradeengine.application.service.pairstop.PairStopService.Moved;
import pl.tradeengine.application.service.pairstop.PairStopService.NoPrice;
import pl.tradeengine.application.service.pairstop.PairStopService.NoStop;
import pl.tradeengine.application.service.pairstop.PairStopService.NotAPair;
import pl.tradeengine.application.service.pairstop.PairStopService.PositionsGone;
import pl.tradeengine.application.service.pairstop.PairStopService.SameDirection;
import pl.tradeengine.application.service.pairstop.PairStopService.SetResult;
import pl.tradeengine.application.service.pairstop.PairStopService.Status;
import pl.tradeengine.application.service.pairstop.PairStopService.UnknownCoin;
import pl.tradeengine.application.service.pairstop.PairStopService.WouldTriggerNow;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.model.pairstop.PairStop;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Teksty SL na parze. Kwoty po polsku: przecinek dziesiętny, znak zawsze widoczny ({@code +2,40 $},
 * {@code −10 $}), bo poziom stopu ma znak i „10 $” nie mówiłoby, po której stronie zera jest.
 */
public final class PairStopMessages {

    private static final String MINUS = "−";

    /** Giełda liczy po cenie mark, stop po ostatniej transakcji — różnica rzędu centów jest normalna. */
    private static final String EXCHANGE_NOTE = " (po cenie mark; stop liczy z ostatniej transakcji)";

    private PairStopMessages() {
    }

    // --- odpowiedzi na komendy ---------------------------------------------------------------------

    public static String reply(SetResult result) {
        return switch (result) {
            case Created created -> "🛡 SL pary " + pair(created.stop()) + ": " + money(created.stop().level())
                    + "\n   " + legs(created.legs())
                    + "\n   wynik teraz: " + money(created.pnl())
                    + " · do stopu: " + distance(created.pnl(), created.stop().level())
                    + "\n   Przy stopie przyjdzie alert — aplikacja niczego nie zamyka (etap 0).";
            case Moved moved -> "🔒 SL pary " + pair(moved.stop()) + " przesunięty: " + money(moved.from())
                    + " → " + money(moved.stop().level())
                    + "\n   wynik teraz: " + money(moved.pnl())
                    + " · do stopu: " + distance(moved.pnl(), moved.stop().level())
                    + (moved.widened() ? "\n⚠️ Stop poszerzony — ryzyko jest teraz większe niż było." : "");
            case NotAPair notAPair -> notAPair(notAPair.open());
            case SameDirection same -> "⚠️ Obie pozycje są w tę samą stronę (" + legs(same.open())
                    + ") — para to long i short. Nic nie ustawiono.";
            case UnknownCoin unknown -> "⚠️ " + unknown.coin()
                    + " nie jest wśród zbieranych rynków — nie mam dla niego cen. Nic nie ustawiono.";
            case NoPrice noPrice -> "⚠️ Brak świeżej ceny " + noPrice.coin()
                    + " — nic nie zmieniono. Ceny są tylko przy włączonym zbieraniu świec.";
            case WouldTriggerNow now -> "⚠️ Wynik pary to teraz " + money(now.pnl()) + " — stop na "
                    + money(now.level()) + " zadziałałby od razu. Nic nie zmieniono.";
            case PositionsGone gone -> ended(gone.stop());
        };
    }

    public static String reply(CancelResult result) {
        return switch (result) {
            case Cancelled cancelled -> "❌ SL pary " + pair(cancelled.stop()) + " (" + money(cancelled.stop().level())
                    + ") usunięty" + cancelled.pnl().map(pnl -> " · wynik " + money(pnl)).orElse("") + ".";
            case NoStop ignored -> "Brak aktywnego SL pary.";
        };
    }

    public static String toast(CancelResult result) {
        return switch (result) {
            case Cancelled ignored -> "SL pary usunięty";
            case NoStop ignored -> "Brak aktywnego SL pary";
        };
    }

    public static String status(Status status) {
        if (status.stop().isPresent()) {
            PairStop stop = status.stop().get();
            StringBuilder text = new StringBuilder(pair(stop));
            text.append(" · wynik ").append(status.pnl().map(PairStopMessages::money).orElse("? (brak ceny)"));
            text.append(" · stop ").append(money(stop.level()));
            status.pnl().ifPresent(pnl -> text.append(" · do stopu ").append(distance(pnl, stop.level())));
            text.append("\n   ").append(legs(status.open()));
            status.ratio().ifPresent(ratio -> text.append(" · ratio ").append(ratio(ratio)));
            status.exchangePnl().ifPresent(pnl -> text.append("\n   giełda: ").append(money(pnl)).append(EXCHANGE_NOTE));
            return text.toString();
        }
        if (status.open().isEmpty()) {
            return "Brak aktywnego SL pary. Na subkoncie nie ma otwartych pozycji.";
        }
        StringBuilder text = new StringBuilder("Brak aktywnego SL pary.\nNa subkoncie: ").append(legs(status.open()));
        status.pnl().ifPresent(pnl -> text.append(" · wynik ").append(money(pnl)));
        status.ratio().ifPresent(ratio -> text.append(" · ratio ").append(ratio(ratio)));
        status.exchangePnl().ifPresent(pnl -> text.append("\n   giełda: ").append(money(pnl)).append(EXCHANGE_NOTE));
        return text.append("\nUstaw: /sl -10").toString();
    }

    private static String notAPair(List<PairLeg> open) {
        if (open.isEmpty()) {
            return "⚠️ Na subkoncie nie ma otwartych pozycji — nie ma czego pilnować.";
        }
        if (open.size() == 1) {
            return "⚠️ Na subkoncie jest tylko jedna pozycja (" + legs(open)
                    + ") — SL pary potrzebuje dwóch: long i short.";
        }
        return "⚠️ Na subkoncie jest " + open.size() + " pozycji (" + legs(open)
                + ") — SL obsługuje jedną parę: dokładnie dwie pozycje, long i short.";
    }

    // --- wiadomości z pilnowania -------------------------------------------------------------------

    public static String triggered(PairStop stop, List<PairLeg> open, BigDecimal pnl) {
        return "🛑 SL PARY " + pair(stop) + ": wynik " + money(pnl) + " (stop " + money(stop.level()) + ")"
                + "\nZAMKNIJ PARĘ: " + legs(open)
                + "\nAplikacja niczego nie zamknęła (etap 0 — tylko alert).";
    }

    public static String ended(PairStop stop) {
        return "ℹ️ Pozycje " + pair(stop) + " zamknięte poza stopem — SL pary (" + money(stop.level())
                + ") zakończony.";
    }

    public static String otherPositions(PairStop stop, List<PairLeg> others) {
        return "⚠️ Na subkoncie jest też: " + legs(others) + ". SL pary " + pair(stop)
                + " liczy dalej tylko " + stop.longCoin() + " i " + stop.shortCoin() + ".";
    }

    public static String priceBlind(PairStop stop, String coin, Duration maxAge) {
        return "⚠️ Brak świeżej ceny " + coin + " od ponad " + duration(maxAge) + " — SL pary " + pair(stop)
                + " nie jest sprawdzany.";
    }

    public static String priceBack(PairStop stop) {
        return "✅ Ceny wróciły — SL pary " + pair(stop) + " znów sprawdzany.";
    }

    public static String readBlind(PairStop stop, Duration after) {
        return "⚠️ Od ponad " + duration(after) + " nie mogę odczytać pozycji subkonta — SL pary " + pair(stop)
                + " liczy na ostatnio znanych nogach.";
    }

    public static String readBack() {
        return "✅ Odczyt pozycji subkonta wrócił.";
    }

    // --- formatowanie ------------------------------------------------------------------------------

    static String pair(PairStop stop) {
        return stop.longCoin() + "/" + stop.shortCoin();
    }

    static String legs(List<PairLeg> legs) {
        return legs.stream().map(PairStopMessages::leg).collect(Collectors.joining(" · "));
    }

    static String leg(PairLeg leg) {
        return (leg.isLong() ? "long " : "short ") + leg.coin() + " " + plain(leg.size().abs().stripTrailingZeros());
    }

    /** Kwota w $ ze znakiem; całe dolary bez {@code ,00} ({@code −10 $}), reszta z dwoma miejscami. */
    static String money(BigDecimal amount) {
        BigDecimal rounded = amount.setScale(2, RoundingMode.HALF_UP);
        String sign = rounded.signum() > 0 ? "+" : rounded.signum() < 0 ? MINUS : "";
        BigDecimal abs = rounded.abs();
        String digits = abs.stripTrailingZeros().scale() <= 0 ? abs.setScale(0, RoundingMode.UNNECESSARY).toPlainString()
                : abs.toPlainString();
        return sign + digits.replace('.', ',') + " $";
    }

    /** Ile wyniku zostało do stopu, bez znaku. */
    static String distance(BigDecimal pnl, BigDecimal level) {
        return money(pnl.subtract(level)).replace("+", "");
    }

    static String ratio(BigDecimal ratio) {
        return plain(ratio.round(new MathContext(5, RoundingMode.HALF_UP)));
    }

    private static String plain(BigDecimal value) {
        return value.toPlainString().replace('.', ',');
    }

    private static String duration(Duration duration) {
        long seconds = duration.toSeconds();
        return seconds < 120 ? seconds + " s" : duration.toMinutes() + " min";
    }
}
