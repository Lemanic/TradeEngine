package pl.tradeengine.backtest;

import pl.tradeengine.backtest.accumulation.AccumulationScorer;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.RandomBaseline;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The accumulation rule on mastermind's timeframes ({@code docs/momentum-accumulation-research.md} 3.23): context
 * H1/M30/M20, window M10…M30, entry M5 or M10 — his M10–H1 "daily setups" — and how many alerts a month that gives
 * against his 50–200 trades. Thresholds −50…−20 (sell mirrored, same numbers with +), spacing 1% between buys of a
 * cycle or none. Quality as always: buys over the median of 300 random sets with the same count per month, the packet
 * scaled to the variant's own monthly count (a ¼ packet would spend the budget on the first four of fifty).
 * Bull market 2022-07 → 2025-10; counts also for 2026-01 → 2026-11. The current pairs are printed for reference.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationMastermindTimeframesBacktest</pre>
 */
public class AccumulationMastermindTimeframesBacktest {

    static final YearMonth FROM = YearMonth.of(2022, 7);
    static final YearMonth TO = YearMonth.of(2025, 11);
    static final YearMonth LATE_FROM = YearMonth.of(2026, 1);
    static final YearMonth LATE_TO = YearMonth.of(2026, 12);

    record Triple(String context, String window, String entry) {
        String name() {
            return context + ">" + window + ">" + entry;
        }
    }

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> tf = new LinkedHashMap<>();
        for (var e : Map.of("M5", 5, "M10", 10, "M15", 15, "M20", 20, "M30", 30, "H1", 60, "H4", 240, "H8", 480, "H12", 720, "D1", 1440).entrySet()) {
            tf.put(e.getKey(), AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(e.getValue())));
        }
        Map<String, List<Bar>> mirrored = new LinkedHashMap<>();
        tf.forEach((k, v) -> mirrored.put(k, SignalMirror.bars(v)));

        List<Candle> d1 = scorer(CandleResampler.resample(m5, Timeframe.D1));
        List<Candle> h1 = scorer(CandleResampler.resample(m5, Timeframe.H1));
        double[] closes = m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray();
        long[] times = m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray();
        RandomBaseline buyRandom = new RandomBaseline(times, closes);
        RandomBaseline sellRandom = new RandomBaseline(times, SignalMirror.prices(closes));
        List<Candle> md1 = SignalMirror.candles(d1);
        List<Candle> mh1 = SignalMirror.candles(h1);

        List<Triple> triples = List.of(
                new Triple("H1", "M30", "M5"), new Triple("H1", "M20", "M5"), new Triple("H1", "M15", "M5"), new Triple("H1", "M10", "M5"),
                new Triple("M30", "M15", "M5"), new Triple("M30", "M10", "M5"), new Triple("M20", "M10", "M5"),
                new Triple("H1", "M30", "M10"), new Triple("H1", "M20", "M10"));
        double[][] thresholds = {{-50, -50}, {-40, -40}, {-30, -30}, {-20, -20}};
        int months = months(FROM, TO);
        int lateMonths = months(LATE_FROM, LATE_TO);

        StringBuilder csv = new StringBuilder("triple,context,window,spacing,buys_per_month,buys_median,buys_min,buys_max,sells_per_month,"
                + "alerts_per_month,late_alerts_per_month,buy_over_random_pp,sell_over_random_pp\n");
        System.out.println("hossa 2022-07 → 2025-10 (" + months + " mies.), 2026-01 → 2026-11 (" + lateMonths + " mies.)");
        System.out.println("trójka            próg     odstęp | zakupy/mies. (mediana, min–max) | sprzedaże/mies. | RAZEM/mies. | 2026 razem/mies. | zakup nad los. | sprzedaż nad los.");
        // the current pairs, for reference
        run(new Triple("H8", "M10", "M5"), new Triple("H12", "M10", "M5"), new double[][]{{-50, -50}}, new double[][]{{-50, -40}}, new double[]{1},
                tf, mirrored, d1, h1, md1, mh1, buyRandom, sellRandom, months, lateMonths, csv);
        run(new Triple("H4", "M15", "M5"), new Triple("D1", "M15", "M5"), new double[][]{{-60, -50}}, new double[][]{{-40, -40}}, new double[]{1},
                tf, mirrored, d1, h1, md1, mh1, buyRandom, sellRandom, months, lateMonths, csv);
        System.out.println("---");
        for (Triple t : triples) {
            run(t, t, thresholds, thresholds, new double[]{1, 0}, tf, mirrored, d1, h1, md1, mh1, buyRandom, sellRandom, months, lateMonths, csv);
        }
        Path out = Path.of("output/btc_accumulation_mastermind_timeframes.csv");
        Files.writeString(out, csv);
        System.out.println("zapisano " + out);
    }

    static void run(Triple buyT, Triple sellT, double[][] buyThr, double[][] sellThr, double[] spacings, Map<String, List<Bar>> tf,
                    Map<String, List<Bar>> mirrored, List<Candle> d1, List<Candle> h1, List<Candle> md1, List<Candle> mh1,
                    RandomBaseline buyRandom, RandomBaseline sellRandom, int months, int lateMonths, StringBuilder csv) {
        for (double spacing : spacings) {
            for (int i = 0; i < buyThr.length; i++) {
                double[] b = buyThr[i];
                double[] s = sellThr[i];
                List<Signal> buys = signals(new MomentumAccumulationSimulator(new Config(b[0], b[1], spacing, 3))
                        .run(tf.get(buyT.entry()), tf.get(buyT.window()), tf.get(buyT.context())));
                List<Signal> sells = signals(new MomentumAccumulationSimulator(new Config(s[0], s[1], spacing, 3))
                        .run(mirrored.get(sellT.entry()), mirrored.get(sellT.window()), mirrored.get(sellT.context())));
                int[] perMonth = perMonth(buys, FROM, TO);
                double buyAvg = Arrays.stream(perMonth).average().orElse(0);
                double sellAvg = Arrays.stream(perMonth(sells, FROM, TO)).average().orElse(0);
                double late = (Arrays.stream(perMonth(buys, LATE_FROM, LATE_TO)).sum() + Arrays.stream(perMonth(sells, LATE_FROM, LATE_TO)).sum()) / (double) lateMonths;
                int packets = Math.max(4, (int) Math.round(buyAvg));
                double buyEdge = overRandom(buys, new AccumulationScorer(new Settings(1000, packets, Duration.ofDays(90)), d1, h1), buyRandom);
                int sellPackets = Math.max(4, (int) Math.round(sellAvg));
                double sellEdge = overRandom(sells, new AccumulationScorer(new Settings(1000, sellPackets, Duration.ofDays(90)), md1, mh1), sellRandom);
                int[] sorted = perMonth.clone();
                Arrays.sort(sorted);
                String name = buyT.equals(sellT) ? buyT.name() : buyT.name() + " / " + sellT.name();
                String thr = String.format(Locale.ROOT, "%.0f/%.0f", b[0], b[1]);
                System.out.printf(Locale.ROOT, "%-17s %-8s %4.0f%%  | %6.1f (%d, %d–%d)            | %6.1f          | %6.1f      | %6.1f           | %+6.2f pp      | %+6.2f pp%n",
                        name, thr, spacing, buyAvg, sorted[sorted.length / 2], sorted[0], sorted[sorted.length - 1], sellAvg,
                        buyAvg + sellAvg, late, buyEdge, sellEdge);
                csv.append(String.format(Locale.ROOT, "%s,%.0f,%.0f,%.0f,%.2f,%d,%d,%d,%.2f,%.2f,%.2f,%.2f,%.2f%n", name.replace(",", ";"),
                        b[0], b[1], spacing, buyAvg, sorted[sorted.length / 2], sorted[0], sorted[sorted.length - 1], sellAvg,
                        buyAvg + sellAvg, late, buyEdge, sellEdge));
            }
        }
    }

    static double overRandom(List<Signal> signals, AccumulationScorer scorer, RandomBaseline random) {
        var s = scorer.score(signals, FROM, TO);
        if (s.signals() < 1) {
            return Double.NaN;
        }
        return s.edgePct() - RandomBaseline.median(random.edges(scorer, signals, FROM, TO, 300, 20261212L));
    }

    static List<Signal> signals(MomentumAccumulationSimulator.Result r) {
        return r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
    }

    static int[] perMonth(List<Signal> signals, YearMonth from, YearMonth toExclusive) {
        int[] n = new int[months(from, toExclusive)];
        for (Signal s : signals) {
            YearMonth ym = YearMonth.from(s.time().atZone(ZoneOffset.UTC));
            if (!ym.isBefore(from) && ym.isBefore(toExclusive)) {
                n[months(from, ym)]++;
            }
        }
        return n;
    }

    static double perMonthAvg(List<Signal> signals, YearMonth from, YearMonth toExclusive) {
        return Arrays.stream(perMonth(signals, from, toExclusive)).average().orElse(0);
    }

    static int months(YearMonth from, YearMonth toExclusive) {
        return (int) from.until(toExclusive, java.time.temporal.ChronoUnit.MONTHS);
    }

    private static List<Candle> scorer(List<PriceCandle> list) {
        return list.stream().map(k -> new Candle(k.openTime().toInstant(), k.closeTime().toInstant(),
                k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }
}
