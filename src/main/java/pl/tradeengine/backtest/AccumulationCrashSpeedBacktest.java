package pl.tradeengine.backtest;

import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Alert;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * How the zone plan accumulates when the fall is fast or slow ({@code docs/momentum-accumulation-research.md} 3.26):
 * the plan assumes a fall from ~50k to a 20–25k bottom over 3–4 months, but its packets follow price levels, not time
 * — what a shorter fall changes is how many signals come on the way. Replayed on the real BTC falls of 2018–2026
 * (Binance), each from its peak (the plan's start price) with the levels relative to it, as in the windows: zone to
 * −40%, survival at −60%, +500 USD at −30%, base 30%, 2x. Both strategies: the dry run (H4/D1 &gt; M15 &gt; M5) and
 * H8 &gt; M10 &gt; M5 / H12 &gt; M10 &gt; M5. Reported at the trough (how much was bought, at what average) and 90 days
 * after it (equity against holding the same deposits).
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationCrashSpeedBacktest</pre>
 */
public class AccumulationCrashSpeedBacktest {

    record Fall(String name, LocalDate peakFrom, LocalDate peakTo, LocalDate troughTo) {}

    record Strategy(String name, List<Alert> alerts) {}

    public static void main(String[] args) throws Exception {
        AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2017, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/binance/btcusdt_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> bars = new HashMap<>();
        Function<String, List<Bar>> tf = n -> bars.computeIfAbsent(n, k -> AccumulationTimeframeGridBacktest.bars(m5, AccumulationTimeframeGridBacktest.TF.get(k)));
        List<Bar> d1 = tf.apply("D1");
        List<Strategy> strategies = List.of(
                strategy("H4/D1>M15>M5 (na sucho)", tf, "H4", "M15", -60, -50, "D1", "M15", -40, -40),
                strategy("H8/H12>M10>M5", tf, "H8", "M10", -50, -50, "H12", "M10", -50, -40));

        List<Fall> falls = List.of(
                new Fall("XI–XII 2018", LocalDate.of(2018, 11, 1), LocalDate.of(2018, 11, 15), LocalDate.of(2018, 12, 31)),
                new Fall("II–III 2020 (covid)", LocalDate.of(2020, 2, 1), LocalDate.of(2020, 2, 29), LocalDate.of(2020, 3, 31)),
                new Fall("IV–VII 2021", LocalDate.of(2021, 4, 1), LocalDate.of(2021, 4, 30), LocalDate.of(2021, 7, 31)),
                new Fall("XI 2021–I 2022", LocalDate.of(2021, 11, 1), LocalDate.of(2021, 11, 30), LocalDate.of(2022, 1, 31)),
                new Fall("IV–VI 2022 (Luna)", LocalDate.of(2022, 3, 15), LocalDate.of(2022, 4, 15), LocalDate.of(2022, 6, 30)),
                new Fall("XI 2022 (FTX)", LocalDate.of(2022, 11, 1), LocalDate.of(2022, 11, 8), LocalDate.of(2022, 11, 30)),
                new Fall("III–VIII 2024", LocalDate.of(2024, 3, 1), LocalDate.of(2024, 3, 31), LocalDate.of(2024, 8, 31)),
                new Fall("I–IV 2025", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 31), LocalDate.of(2025, 4, 30)),
                new Fall("X 2025–XI 2026", LocalDate.of(2025, 10, 1), LocalDate.of(2025, 10, 31), LocalDate.of(2026, 11, 17)));

        System.out.println("spadek               szczyt → dołek (dni, spadek) | strategia               | do dołka: zakupy, wydane USD z wpłat, średnia cena (vs szczyt, vs dołek), BTC, lewar | 90 dni po dołku: kapitał / hold");
        for (Fall f : falls) {
            Bar peak = extreme(d1, f.peakFrom(), f.peakTo(), true);
            Bar trough = extreme(d1, peak.closeTime().toLocalDate(), f.troughTo(), false);
            Instant from = peak.closeTime().toInstant();
            Instant bottom = trough.closeTime().toInstant();
            long days = Duration.between(from, bottom).toDays();
            double drop = trough.close() / peak.close() - 1;
            for (Strategy s : strategies) {
                Instant after = bottom.plus(Duration.ofDays(90));
                Run atBottom = run(d1, s.alerts(), from, bottom, peak.close());
                Run later = run(d1, s.alerts(), from, after, peak.close());
                System.out.printf(Locale.ROOT, "%-20s %6.0f → %6.0f (%3d dni, %+4.0f%%) | %-23s | %2d zak. %d sprz., kupione za %4.0f USD (wpłaty %4.0f), śr. zakupu %6.0f (%+4.0f%% vs szczyt, %+4.0f%% vs dołek), %.4f BTC, %.2fx, pożyczka %4.0f | %5.0f / %5.0f (%.2f)%n",
                        f.name(), peak.close(), trough.close(), days, drop * 100, s.name(), atBottom.buys, atBottom.sells, atBottom.spent,
                        atBottom.deposited, atBottom.avg, (atBottom.avg / peak.close() - 1) * 100, (atBottom.avg / trough.close() - 1) * 100,
                        atBottom.btc, atBottom.leverage, atBottom.loan, later.equity, later.hold, later.equity / later.hold);
            }
        }
    }

    /** {@code avg} is the average price of the buys (what was paid per BTC bought), sales left out. */
    record Run(int buys, int sells, double spent, double deposited, double avg, double btc, double leverage, double loan,
               double equity, double hold) {}

    /** The zone plan from {@code from} to {@code to}, levels relative to {@code start}; equity marked at {@code to}. */
    static Run run(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start) {
        AccumulationLedger.Settings plan = new AccumulationLedger.Settings(500, start * 0.4, start * 0.6, 0.7, 2.0, 0.3,
                2.5, 0.1095, 30, 0.0125, 10, List.of(new AccumulationLedger.TopUp(start * 0.7, 500)),
                AccumulationLedger.SellMode.REPAY_LOAN);
        AccumulationLedger ledger = new AccumulationLedger(plan, AccumulationLedger.State.start(500, from));
        double holdBtc = 500 / start;
        int ai = 0;
        while (ai < alerts.size() && !alerts.get(ai).time().isAfter(from)) {
            ai++;
        }
        double last = start;
        double buyUsd = 0;
        double buyBtc = 0;
        int buys = 0;
        int sells = 0;
        for (Bar day : d1) {
            Instant close = day.closeTime().toInstant();
            if (!close.isAfter(from) || close.isAfter(to)) {
                continue;
            }
            while (ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                if (ledger.state().liquidated()) {
                    continue;
                }
                if (a.buy()) {
                    if (ledger.topUp(a.price()).isPresent()) {
                        holdBtc += 500 / a.price();
                    }
                    var fill = ledger.buy(a.price(), a.time());
                    if (fill.done()) {
                        buyUsd += fill.usd();
                        buyBtc += fill.btc();
                        buys++;
                    }
                } else if (ledger.sell(a.price(), a.time()).done()) {
                    sells++;
                }
            }
            ledger.accrueFunding(day.close(), Duration.ofDays(1));
            ledger.liquidateIfBelow(day.low(), close);
            if (!ledger.state().liquidated() && ledger.topUp(day.close()).isPresent()) {
                holdBtc += 500 / day.close();
            }
            last = day.close();
        }
        AccumulationLedger.State st = ledger.state();
        var snap = ledger.snapshot(last);
        return new Run(buys, sells, buyUsd, st.deposited(), buyBtc > 0 ? buyUsd / buyBtc : Double.NaN, st.btc(),
                snap.leverage(), snap.loan(), snap.equity(), holdBtc * last);
    }

    static Bar extreme(List<Bar> d1, LocalDate from, LocalDate to, boolean max) {
        Bar best = null;
        for (Bar b : d1) {
            LocalDate day = b.openTime().toLocalDate();
            if (day.isBefore(from) || day.isAfter(to)) {
                continue;
            }
            if (best == null || (max ? b.close() > best.close() : b.close() < best.close())) {
                best = b;
            }
        }
        return best;
    }

    static Strategy strategy(String name, Function<String, List<Bar>> tf, String bc, String bw, double bcb, double bwb,
                             String sc, String sw, double scb, double swb) {
        var b = new MomentumAccumulationSimulator(new Config(bcb, bwb, 1, 3)).run(tf.apply("M5"), tf.apply(bw), tf.apply(bc));
        var s = new MomentumAccumulationSimulator(new Config(scb, swb, 1, 3)).run(SignalMirror.bars(tf.apply("M5")),
                SignalMirror.bars(tf.apply(sw)), SignalMirror.bars(tf.apply(sc)));
        return new Strategy(name, AccumulationZoneFilterBacktest.merge(
                b.buys().stream().map(x -> new Alert(x.time().toInstant(), true, x.price())).toList(),
                s.buys().stream().map(x -> new Alert(x.time().toInstant(), false, 1 / x.price())).toList()));
    }
}
