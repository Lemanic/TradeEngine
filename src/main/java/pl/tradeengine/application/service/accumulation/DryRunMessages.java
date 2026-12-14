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
                m.append(String.format(PL, "paczka %s USD = %s BTC · %s kapitału", usd(f.usd()), btc(f.btc()),
                        pct(f.usd() / after.equity())));
                if (f.baseUsd() > 0) {
                    m.append(String.format(PL, " (w tym baza %s USD)", usd(f.baseUsd())));
                }
                double target = s.ledger().targetPrice();
                m.append(a.price() > target
                        ? String.format(PL, " · do końca strefy %s jeszcze %s%%", usd(target), num1((1 - target / a.price()) * 100))
                        : String.format(PL, " · pod końcem strefy %s, przetrwanie %s", usd(target), usd(s.ledger().floorPrice())));
                if (f.capped()) {
                    m.append(String.format(PL, " (przycięte do limitu %.1fx)", s.ledger().maxLeverage()));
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
                m.append(String.format(PL, "sprzedane %s BTC = %s USD (%s BTC na koncie) — spłata całej pożyczki, lewar 1x, bez likwidacji%n",
                        btc(f.btc()), usd(f.usd()), pct(f.btc() / before)));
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
        String head = zoneHeader(s.symbol().code(), s.buy(), s.sell(), z);
        return z.opened() ? head : head + '\n' + account(account, s);
    }

    /** The zone part of a zone message, without the account; an opened zone's text is complete. */
    static String zoneHeader(String symbol, AccumulationDryRunService.Side buy, AccumulationDryRunService.Side sell, Zone z) {
        AccumulationDryRunService.Side side = z.buy() ? buy : sell;
        AccumulationRule.Config c = side.config();
        AccumulationRule.Cycle cycle = z.cycle();
        double sign = z.buy() ? 1 : -1;
        String kind = z.buy() ? "zakupu" : "sprzedaży";
        StringBuilder m = new StringBuilder();
        if (z.opened()) {
            m.append(String.format(PL, "%s %s · strefa %s otwarta (na sucho)%n", z.buy() ? "🟦" : "🟧", symbol, kind));
            m.append(String.format(PL, "cykl %d · %s wt1 %s %s %s · cena %s%n", cycle.number(), side.context(),
                    wt(sign * cycle.startContextWt1()), z.buy() ? "<" : ">", wt(sign * c.contextBelow()), usd(z.price())));
            m.append(String.format(PL, "%s: %s %s, gdy %s wt1 %s %s · kolejna ≥ %s%% %s · koniec %d świece %s po %s %s",
                    z.buy() ? "kupno" : "sprzedaż", z.buy() ? "dołek" : "szczyt", side.entry(), side.window(),
                    z.buy() ? "<" : ">", wt(sign * c.windowBelow()), num(c.minDropPct()), z.buy() ? "niżej" : "wyżej",
                    c.contextBarsAfterTrough(), side.context(), z.buy() ? "dołku" : "szczycie", side.context()));
            return m.toString();
        }
        m.append(String.format(PL, "⬜ %s · strefa %s zamknięta (na sucho)%n", symbol, kind));
        m.append(String.format(PL, "cykl %d · trwała %s · %s: %d · %s %s wt1 %s", cycle.number(),
                duration(Duration.between(cycle.start(), cycle.end())), z.buy() ? "zakupy" : "sprzedaże",
                cycle.signals().size(), z.buy() ? "najniżej" : "najwyżej", side.context(), wt(sign * cycle.lowestContextWt1())));
        if (!Double.isNaN(cycle.low())) {
            double low = z.buy() ? cycle.low() : 1 / cycle.high();
            double high = z.buy() ? cycle.high() : 1 / cycle.low();
            m.append(String.format(PL, " · cena %s – %s", usd(low), usd(high)));
        }
        return m.toString();
    }

    /** The wt1 line of a signal: a sale's wt1 comes from the mirrored rule, so it is negated back. */
    static String signalLine(AccumulationDryRunService.Side buySide, AccumulationDryRunService.Side sellSide, boolean buy,
                             AccumulationRule.Signal sig) {
        AccumulationDryRunService.Side side = buy ? buySide : sellSide;
        double sign = buy ? 1 : -1;
        return String.format(PL, "cykl %d · %s %d · wt1 %s %s · %s %s · %s %s", sig.cycle(), buy ? "zakup" : "sprzedaż",
                sig.number(), side.context(), wt(sign * sig.contextWt1()), side.window(), wt(sign * sig.windowWt1()),
                side.entry(), wt(sign * sig.entryWt1()));
    }

    static String topUp(Settings s, AccumulationLedger.TopUp t, double price, AccumulationLedger.Snapshot after) {
        return String.format(PL, "💰 %s · dopłata (na sucho) %s USD przy %s%n", s.symbol().code(), usd(t.usd()), usd(price))
                + String.format(PL, "Na prawdziwym koncie: przelej teraz %s USD na subkonto.%n", usd(t.usd()))
                + account(after, s);
    }

    static String liquidationWarning(Settings s, AccumulationLedger.Snapshot a, double price, double distancePct) {
        return String.format(PL, "⚠️ %s · do likwidacji zostało %s%% (na sucho)%n", s.symbol().code(), num1(distancePct))
                + String.format(PL, "cena %s · likwidacja %s · bez stopu: dopłata obniża cenę likwidacji%n", usd(price),
                usd(a.liquidationPrice()))
                + account(a, s);
    }

    static String liquidated(Settings s, AccumulationLedger.Snapshot before, AccumulationLedger.State after) {
        return String.format(PL, "💥 %s · LIKWIDACJA (na sucho) przy ok. %s%n", s.symbol().code(), usd(before.liquidationPrice()))
                + String.format(PL, "konto wyzerowane: wpłacone %s USD, zakupy %d, sprzedaże %d, funding %s USD.%n",
                usd(after.deposited()), after.buys(), after.sells(), usd(after.fundingPaid()))
                + "Bot nie kupuje dalej. Usuń plik stanu (state-file), żeby zacząć od nowa.";
    }

    static String started(Settings s, AccumulationLedger ledger, double price, boolean fresh, String how,
                          Optional<AccumulationRule.Cycle> buyCycle, Optional<AccumulationRule.Cycle> sellCycle) {
        StringBuilder m = new StringBuilder();
        m.append(String.format(PL, "🧪 Akumulacja na sucho · %s · %s (%s)%n", s.symbol().code(),
                fresh ? "nowe konto wirtualne" : "wznowione", how));
        AccumulationLedger.Settings l = s.ledger();
        m.append(String.format(PL, "zasady: strefa zakupów do %s, przetrwanie %s (strata przy nim maks. %s%% wpłat), baza %s%% przy pierwszym zakupie, limit %.1fx, %s%n",
                usd(l.targetPrice()), usd(l.floorPrice()), num1(l.lossAtFloor() * 100), num1(l.basePositionShare() * 100),
                l.maxLeverage(), l.sellMode() == AccumulationLedger.SellMode.REPAY_LOAN ? "sprzedaż spłaca pożyczkę" : "bez sprzedaży"));
        m.append(String.format(PL, "dopłaty: %s · kupno %s>%s>%s, sprzedaż %s>%s>%s%n", topUps(l),
                s.buy().context(), s.buy().window(), s.buy().entry(), s.sell().context(), s.sell().window(), s.sell().entry()));
        m.append(String.format(PL, "strefa zakupu: %s · strefa sprzedaży: %s%n", running(buyCycle), running(sellCycle)));
        if (!Double.isNaN(price)) {
            m.append(account(ledger.snapshot(price), s));
        }
        return m.toString().stripTrailing();
    }

    private static String account(AccumulationLedger.Snapshot a, Settings s) {
        double price = a.btc() > 0 ? a.positionUsd() / a.btc() : Double.NaN;
        String liquidation = a.liquidationPrice() > 0
                ? String.format(PL, "likwidacja %s (%s%% niżej)", usd(a.liquidationPrice()),
                num1((1 - a.liquidationPrice() / price) * 100))
                : "bez likwidacji";
        return String.format(PL, "konto: kapitał %s USD (%+.1f%% od wpłat %s) · BTC %s · pozycja %s USD · lewar %.2fx · pożyczka %s USD · %s",
                usd(a.equity()), a.returnPct(), usd(a.deposited()), btc(a.btc()), usd(a.positionUsd()), a.leverage(),
                usd(a.loan()), liquidation);
    }

    private static String topUps(AccumulationLedger.Settings l) {
        if (l.topUps().isEmpty()) {
            return "brak";
        }
        return String.join(", ", l.topUps().stream().map(t -> usd(t.usd()) + " USD przy " + usd(t.price())).toList());
    }

    static String num1(double v) {
        return String.format(PL, "%.1f", v);
    }

    static String running(Optional<AccumulationRule.Cycle> cycle) {
        return cycle.map(c -> String.format(PL, "trwa (cykl %d)", c.number())).orElse("brak");
    }

    static String duration(Duration d) {
        long hours = d.toHours();
        return hours >= 24 ? String.format(PL, "%d d %d h", hours / 24, hours % 24) : String.format(PL, "%d h", hours);
    }

    static String num(double v) {
        return v == Math.rint(v) ? String.format(PL, "%.0f", v) : String.format(PL, "%s", v);
    }

    static String pct(double share) {
        return String.format(PL, "%.1f%%", share * 100);
    }

    static String usd(double v) {
        return String.format(PL, "%,.2f", v);
    }

    static String btc(double v) {
        return String.format(PL, "%.6f", v);
    }

    static String wt(double v) {
        return String.format(PL, "%+.1f", v);
    }
}
