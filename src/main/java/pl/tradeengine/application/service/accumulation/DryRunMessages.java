package pl.tradeengine.application.service.accumulation;

import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Action;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Settings;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Zone;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/** Telegram texts of the accumulation dry run: what the bot would do and the virtual account after it. */
final class DryRunMessages {

    private static final Locale PL = Locale.forLanguageTag("pl-PL");

    private DryRunMessages() {
    }

    static String action(Settings s, Action a, AccumulationLedger.State state) {
        AccumulationLedger.Fill f = a.fill();
        AccumulationLedger.Snapshot after = f.after();
        String symbol = s.symbol().code();
        StringBuilder m = new StringBuilder();
        if (a.buy()) {
            m.append(String.format(PL, "🧪 %s · KUP (na sucho) po %s%n", symbol, usd(a.price())));
            m.append(String.format(PL, "cykl %d · zakup %d · wt1 %s %s · %s %s · %s %s%n", a.signal().cycle(),
                    a.signal().number(), s.buy().context(), wt(a.signal().contextWt1()), s.buy().window(),
                    wt(a.signal().windowWt1()), s.buy().entry(), wt(a.signal().entryWt1())));
            if (f.done()) {
                // Equity is the same before and after a buy (no fees), so the share is of the capital it was sized on.
                double share = f.usd() / after.equity();
                m.append(String.format(PL, "paczka %s USD = %s BTC · %s kapitału", usd(f.usd()), btc(f.btc()), pct(share)));
                if (share < s.ledger().buyFraction() - 1e-9) {
                    m.append(String.format(PL, " (przycięte do limitu %.1fx, pełna paczka %s)", s.ledger().maxExposure(),
                            pct(s.ledger().buyFraction())));
                }
                m.append('\n');
            } else {
                m.append("pominięty: ").append(f.reason()).append('\n');
            }
        } else {
            m.append(String.format(PL, "🧪 %s · SPRZEDAJ (na sucho) po %s%n", symbol, usd(a.price())));
            m.append(String.format(PL, "cykl %d · sprzedaż %d · wt1 %s %s · %s %s · %s %s%n", a.signal().cycle(),
                    a.signal().number(), s.sell().context(), wt(-a.signal().contextWt1()), s.sell().window(),
                    wt(-a.signal().windowWt1()), s.sell().entry(), wt(-a.signal().entryWt1())));
            if (f.done()) {
                double before = after.btc() + f.btc();
                m.append(String.format(PL, "sprzedane %s BTC = %s USD · %s kapitału · %s BTC na koncie (wszystko ponad core)%n",
                        btc(f.btc()), usd(f.usd()), pct(f.usd() / after.equity()), pct(f.btc() / before)));
            } else {
                m.append("bez sprzedaży: ").append(f.reason()).append('\n');
            }
        }
        m.append(account(after, s));
        return m.toString().stripTrailing();
    }

    /**
     * A zone opened or closed. A sell zone's cycle comes from the mirrored rule, so its wt1 is negated and its price
     * range inverted back here.
     */
    static String zone(Settings s, Zone z, AccumulationLedger.Snapshot account) {
        AccumulationDryRunService.Side side = z.buy() ? s.buy() : s.sell();
        AccumulationRule.Config c = side.config();
        AccumulationRule.Cycle cycle = z.cycle();
        double sign = z.buy() ? 1 : -1;
        String kind = z.buy() ? "zakupu" : "sprzedaży";
        StringBuilder m = new StringBuilder();
        if (z.opened()) {
            m.append(String.format(PL, "%s %s · strefa %s otwarta (na sucho)%n", z.buy() ? "🟦" : "🟧", s.symbol().code(), kind));
            m.append(String.format(PL, "cykl %d · %s wt1 %s %s %s · cena %s%n", cycle.number(), side.context(),
                    wt(sign * cycle.startContextWt1()), z.buy() ? "<" : ">", wt(sign * c.contextBelow()), usd(z.price())));
            m.append(String.format(PL, "%s: %s %s, gdy %s wt1 %s %s · kolejna ≥ %s%% %s · koniec %d świece %s po %s %s",
                    z.buy() ? "kupno" : "sprzedaż", z.buy() ? "dołek" : "szczyt", side.entry(), side.window(),
                    z.buy() ? "<" : ">", wt(sign * c.windowBelow()), num(c.minDropPct()), z.buy() ? "niżej" : "wyżej",
                    c.contextBarsAfterTrough(), side.context(), z.buy() ? "dołku" : "szczycie", side.context()));
            return m.toString();
        }
        m.append(String.format(PL, "⬜ %s · strefa %s zamknięta (na sucho)%n", s.symbol().code(), kind));
        m.append(String.format(PL, "cykl %d · trwała %s · %s: %d · %s %s wt1 %s", cycle.number(),
                duration(Duration.between(cycle.start(), cycle.end())), z.buy() ? "zakupy" : "sprzedaże",
                cycle.signals().size(), z.buy() ? "najniżej" : "najwyżej", side.context(), wt(sign * cycle.lowestContextWt1())));
        if (!Double.isNaN(cycle.low())) {
            double low = z.buy() ? cycle.low() : 1 / cycle.high();
            double high = z.buy() ? cycle.high() : 1 / cycle.low();
            m.append(String.format(PL, " · cena %s – %s", usd(low), usd(high)));
        }
        m.append('\n').append(account(account, s));
        return m.toString();
    }

    static String started(Settings s, AccumulationLedger ledger, double price, boolean fresh, String how,
                          Optional<AccumulationRule.Cycle> buyCycle, Optional<AccumulationRule.Cycle> sellCycle) {
        StringBuilder m = new StringBuilder();
        m.append(String.format(PL, "🧪 Akumulacja na sucho · %s · %s (%s)%n", s.symbol().code(),
                fresh ? "nowe konto wirtualne" : "wznowione", how));
        m.append(String.format(PL, "zasady: zakup %.0f%% kapitału, limit %.1fx, core %.0f%% · kupno %s>%s>%s, sprzedaż %s>%s>%s%n",
                s.ledger().buyFraction() * 100, s.ledger().maxExposure(), s.ledger().coreFraction() * 100,
                s.buy().context(), s.buy().window(), s.buy().entry(), s.sell().context(), s.sell().window(), s.sell().entry()));
        m.append(String.format(PL, "strefa zakupu: %s · strefa sprzedaży: %s%n", running(buyCycle), running(sellCycle)));
        if (!Double.isNaN(price)) {
            m.append(account(ledger.snapshot(price), s));
        }
        return m.toString().stripTrailing();
    }

    private static String account(AccumulationLedger.Snapshot a, Settings s) {
        double price = a.btc() > 0 ? a.positionUsd() / a.btc() : Double.NaN;
        String core = a.coreBtc() > 0 && !Double.isNaN(price)
                ? String.format(PL, "%s BTC = %s USD, %s kapitału", btc(a.coreBtc()), usd(a.coreBtc() * price),
                pct(a.coreBtc() * price / a.equity()))
                : btc(a.coreBtc()) + " BTC";
        return String.format(PL, "konto: kapitał %s USD (%+.1f%% od %s) · BTC %s · core %s · pozycja %s USD · lewar %.2fx · pożyczka %s USD",
                usd(a.equity()), a.returnPct(), usd(s.ledger().startCapital()), btc(a.btc()), core,
                usd(a.positionUsd()), a.exposure(), usd(a.loan()));
    }

    private static String running(Optional<AccumulationRule.Cycle> cycle) {
        return cycle.map(c -> String.format(PL, "trwa (cykl %d)", c.number())).orElse("brak");
    }

    private static String duration(Duration d) {
        long hours = d.toHours();
        return hours >= 24 ? String.format(PL, "%d d %d h", hours / 24, hours % 24) : String.format(PL, "%d h", hours);
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.format(PL, "%.0f", v) : String.format(PL, "%s", v);
    }

    private static String pct(double share) {
        return String.format(PL, "%.1f%%", share * 100);
    }

    private static String usd(double v) {
        return String.format(PL, "%,.2f", v);
    }

    private static String btc(double v) {
        return String.format(PL, "%.6f", v);
    }

    private static String wt(double v) {
        return String.format(PL, "%+.1f", v);
    }
}
