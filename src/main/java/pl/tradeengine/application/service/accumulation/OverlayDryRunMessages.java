package pl.tradeengine.application.service.accumulation;

import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Zone;
import pl.tradeengine.application.service.accumulation.OverlayDryRunService.Action;
import pl.tradeengine.application.service.accumulation.OverlayDryRunService.Settings;
import pl.tradeengine.domain.accumulation.OverlayLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;

import java.util.Locale;
import java.util.Optional;

import static pl.tradeengine.application.service.accumulation.DryRunMessages.num1;
import static pl.tradeengine.application.service.accumulation.DryRunMessages.pct;
import static pl.tradeengine.application.service.accumulation.DryRunMessages.running;
import static pl.tradeengine.application.service.accumulation.DryRunMessages.usd;

/** Telegram texts of the HODL-plus-overlay dry run: what the bot would do and the account against HODL after it. */
final class OverlayDryRunMessages {

    private static final Locale PL = Locale.forLanguageTag("pl-PL");

    private OverlayDryRunMessages() {
    }

    static String action(Settings s, Action a) {
        OverlayLedger.Fill f = a.fill();
        String symbol = s.symbol().code();
        StringBuilder m = new StringBuilder();
        if (a.takeProfit()) {
            m.append(String.format(PL, "🎯 %s · TP nakładki (na sucho) po %s%n", symbol, usd(a.price())));
            m.append(String.format(PL, "cena +%s%% nad średnią dokładek · ", num1(s.ledger().takeProfitPct())));
            m.append(repaid(f)).append('\n');
        } else if (a.buy()) {
            m.append(String.format(PL, "🧪 %s · DOKŁADKA (na sucho) po %s%n", symbol, usd(a.price())));
            m.append(DryRunMessages.signalLine(s.buy(), s.sell(), true, a.signal())).append('\n');
            if (f.done()) {
                m.append(String.format(PL, "pożyczone %s USD = %s szt. · %s kapitału", usd(f.usd()), units(f.units()),
                        pct(f.usd() / f.after().equity())));
                if (f.capped()) {
                    m.append(String.format(PL, " (przycięte do limitu %.2fx)", s.ledger().maxLeverage()));
                }
                m.append('\n');
                if (f.after().takeProfitPrice() > 0) {
                    m.append(String.format(PL, "TP przy %s (+%s%% od średniej dokładek %s)%n", usd(f.after().takeProfitPrice()),
                            num1(s.ledger().takeProfitPct()), usd(f.after().overlayAvgPrice())));
                }
            } else {
                m.append("pominięta: ").append(f.reason()).append('\n');
            }
        } else {
            m.append(String.format(PL, "🧪 %s · SPŁATA (na sucho) po %s — sygnał sprzedaży%n", symbol, usd(a.price())));
            m.append(DryRunMessages.signalLine(s.buy(), s.sell(), false, a.signal())).append('\n');
            m.append(f.done() ? repaid(f) : "bez spłaty: " + f.reason()).append('\n');
        }
        m.append(account(f.after()));
        return m.toString().stripTrailing();
    }

    static String zone(Settings s, Zone z, OverlayLedger.Snapshot account) {
        String head = DryRunMessages.zoneHeader(s.symbol().code(), s.buy(), s.sell(), z);
        return z.opened() ? head : head + '\n' + account(account);
    }

    static String liquidationWarning(Settings s, OverlayLedger.Snapshot a, double distancePct) {
        return String.format(PL, "⚠️ %s · do likwidacji zostało %s%% (na sucho)%n", s.symbol().code(), num1(distancePct))
                + String.format(PL, "cena %s · likwidacja %s · bez stopu: spłata przyjdzie z TP albo sygnałem sprzedaży%n",
                usd(a.price()), usd(a.liquidationPrice()))
                + account(a);
    }

    static String liquidated(Settings s, OverlayLedger.Snapshot before, OverlayLedger.State after) {
        return String.format(PL, "💥 %s · LIKWIDACJA (na sucho) przy ok. %s%n", s.symbol().code(), usd(before.price()))
                + String.format(PL, "konto wyzerowane: start %s USD, dokładki %d, spłaty %d (w tym TP %d), funding %s USD.%n",
                usd(after.startCapital()), after.buys(), after.repays(), after.takeProfits(), usd(after.fundingPaid()))
                + "Bot nie kupuje dalej. Usuń plik stanu (state-file), żeby zacząć od nowa.";
    }

    static String started(Settings s, OverlayLedger ledger, double price, boolean fresh, String how,
                          Optional<AccumulationRule.Cycle> buyCycle, Optional<AccumulationRule.Cycle> sellCycle) {
        OverlayLedger.Settings l = s.ledger();
        OverlayLedger.State st = ledger.state();
        StringBuilder m = new StringBuilder();
        m.append(String.format(PL, "🧪 HODL + nakładka na sucho · %s · %s (%s)%n", s.symbol().code(),
                fresh ? "nowe konto wirtualne" : "wznowione", how));
        m.append(String.format(PL, "rdzeń: %s USD kupione po %s = %s szt., trzymane zawsze (to jest HODL, z nim porównujemy)%n",
                usd(st.startCapital()), usd(st.startPrice()), units(st.coreUnits())));
        m.append(String.format(PL, "nakładka: na sygnale kupna pożyczka %s kapitału, do %.2fx · spłata na sygnale sprzedaży%s · bez SL%n",
                pct(l.packetShare()), l.maxLeverage(),
                l.takeProfitPct() > 0 ? String.format(PL, " albo przy TP +%s%% od średniej dokładek", num1(l.takeProfitPct())) : ""));
        m.append(String.format(PL, "kupno %s>%s>%s, sprzedaż %s>%s>%s · strefa zakupu: %s · strefa sprzedaży: %s%n",
                s.buy().context(), s.buy().window(), s.buy().entry(), s.sell().context(), s.sell().window(), s.sell().entry(),
                running(buyCycle), running(sellCycle)));
        m.append(account(ledger.snapshot(price)));
        return m.toString().stripTrailing();
    }

    private static String repaid(OverlayLedger.Fill f) {
        OverlayLedger.Snapshot a = f.after();
        return String.format(PL, "sprzedane %s szt. = %s USD, pożyczka spłacona, lewar 1x · zostaje %s szt. (rdzeń %s, %+.2f%% sztuk ponad HODL)",
                units(f.units()), usd(f.usd()), units(a.units()), units(a.coreUnits()), (a.units() / a.coreUnits() - 1) * 100);
    }

    static String account(OverlayLedger.Snapshot a) {
        String liquidation = a.liquidationPrice() > 0
                ? String.format(PL, "likwidacja %s (%s%% niżej)", usd(a.liquidationPrice()), num1((1 - a.liquidationPrice() / a.price()) * 100))
                : "bez likwidacji";
        String tp = a.takeProfitPrice() > 0 ? String.format(PL, " · TP %s", usd(a.takeProfitPrice())) : "";
        return String.format(PL, "konto: kapitał %s USD (%+.1f%% od %s) · HODL %s USD · konto/HODL %s · sztuki %s (rdzeń %s, po spłacie %s) · lewar %.2fx · pożyczka %s USD%s · %s",
                usd(a.equity()), a.returnPct(), usd(a.startCapital()), usd(a.holdEquity()), ratio(a.vsHold()), units(a.units()),
                units(a.coreUnits()), units(a.netUnits()), a.leverage(), usd(a.loan()), tp, liquidation);
    }

    private static String ratio(double v) {
        return String.format(PL, "%.3f", v);
    }

    private static String units(double v) {
        return String.format(PL, "%.4f", v);
    }
}
