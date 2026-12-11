package pl.tradeengine.application.service.accumulation;

import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Action;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Settings;
import pl.tradeengine.domain.accumulation.AccumulationLedger;

import java.util.Locale;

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
                m.append(String.format(PL, "paczka %s USD = %s BTC (%.0f%% kapitału)%n", usd(f.usd()), btc(f.btc()),
                        s.ledger().buyFraction() * 100));
            } else {
                m.append("pominięty: ").append(f.reason()).append('\n');
            }
        } else {
            m.append(String.format(PL, "🧪 %s · SPRZEDAJ (na sucho) po %s%n", symbol, usd(a.price())));
            m.append(String.format(PL, "cykl %d · sprzedaż %d · wt1 %s %s · %s %s · %s %s%n", a.signal().cycle(),
                    a.signal().number(), s.sell().context(), wt(-a.signal().contextWt1()), s.sell().window(),
                    wt(-a.signal().windowWt1()), s.sell().entry(), wt(-a.signal().entryWt1())));
            if (f.done()) {
                m.append(String.format(PL, "sprzedane %s BTC = %s USD (wszystko ponad core)%n", btc(f.btc()), usd(f.usd())));
            } else {
                m.append("bez sprzedaży: ").append(f.reason()).append('\n');
            }
        }
        m.append(account(after, s));
        return m.toString().stripTrailing();
    }

    static String started(Settings s, AccumulationLedger ledger, double price, boolean fresh, String how,
                          boolean buyCycle, boolean sellCycle) {
        StringBuilder m = new StringBuilder();
        m.append(String.format(PL, "🧪 Akumulacja na sucho · %s · %s (%s)%n", s.symbol().code(),
                fresh ? "nowe konto wirtualne" : "wznowione", how));
        m.append(String.format(PL, "zasady: zakup %.0f%% kapitału, limit %.1fx, core %.0f%% · kupno %s>%s>%s, sprzedaż %s>%s>%s%n",
                s.ledger().buyFraction() * 100, s.ledger().maxExposure(), s.ledger().coreFraction() * 100,
                s.buy().context(), s.buy().window(), s.buy().entry(), s.sell().context(), s.sell().window(), s.sell().entry()));
        m.append(String.format(PL, "cykl zakupu: %s · cykl sprzedaży: %s%n", buyCycle ? "trwa" : "brak", sellCycle ? "trwa" : "brak"));
        if (!Double.isNaN(price)) {
            m.append(account(ledger.snapshot(price), s));
        }
        return m.toString().stripTrailing();
    }

    private static String account(AccumulationLedger.Snapshot a, Settings s) {
        return String.format(PL, "konto: kapitał %s USD (%+.1f%% od %s) · BTC %s (core %s) · pozycja %s USD · lewar %.2fx · pożyczka %s USD",
                usd(a.equity()), a.returnPct(), usd(s.ledger().startCapital()), btc(a.btc()), btc(a.coreBtc()),
                usd(a.positionUsd()), a.exposure(), usd(a.loan()));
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
