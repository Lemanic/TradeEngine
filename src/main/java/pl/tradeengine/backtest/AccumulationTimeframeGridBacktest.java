package pl.tradeengine.backtest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.backtest.AccumulationGridBacktest.PeriodDef;
import pl.tradeengine.backtest.accumulation.AccumulationScorer;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Score;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
import pl.tradeengine.backtest.accumulation.RandomBaseline;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The accumulation buy rule (context &gt; window &gt; entry, wt1 thresholds) on every timeframe of ours and of the
 * mastermind notes over the last bull market, 2022-07 → 2025-10 ({@code docs/momentum-accumulation-research.md} 3.15).
 * Timeframes the app does not know (M10, M20, H3) exist only here: candles are built from M5 by duration, aligned to
 * UTC from the epoch like {@code CandleBuckets} — checked identical to TradingView's exports of 2026-12-12.
 * Scored like the grid: the edge over DCA minus the median of 1000 random signal sets, in points.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationTimeframeGridBacktest</pre>
 * Check of chosen triples on other data: {@code -Dexec.args="binance H8>M10>M5,H4>M15>M5"} — Binance BTCUSDT,
 * periods 2018–2019, 2020–2021, 2022-01..06 (before the bull market the grid was run on).
 * TAO ({@code -Dexec.args=tao}, with {@code sell} for selling): CRYPTO:TAOBUSD M5 from {@code data/tao_m5.csv}
 * (TradingView exports, git-ignored), 2023-11 → 2026-11, chosen on 2023-11..2025-04, checked on 2025-05..2026-11
 * (part 3.27).
 */
public class AccumulationTimeframeGridBacktest {

    private static final Logger log = LoggerFactory.getLogger(AccumulationTimeframeGridBacktest.class);

    static final Map<String, Duration> TF = new LinkedHashMap<>();

    static {
        TF.put("M5", Duration.ofMinutes(5));
        TF.put("M10", Duration.ofMinutes(10));
        TF.put("M15", Duration.ofMinutes(15));
        TF.put("M20", Duration.ofMinutes(20));
        TF.put("M30", Duration.ofMinutes(30));
        TF.put("H1", Duration.ofHours(1));
        TF.put("H2", Duration.ofHours(2));
        TF.put("H3", Duration.ofHours(3));
        TF.put("H4", Duration.ofHours(4));
        TF.put("H8", Duration.ofHours(8));
        TF.put("H12", Duration.ofHours(12));
        TF.put("D1", Duration.ofDays(1));
        TF.put("D2", Duration.ofDays(2));
        TF.put("D3", Duration.ofDays(3));
    }

    static final List<String> ENTRY = List.of("M5", "M10", "M15");
    static final List<String> WINDOW = List.of("M10", "M15", "M20", "M30", "H1");
    static List<String> CONTEXT = List.of("H1", "H2", "H3", "H4", "H8", "H12", "D1");
    static double[] CONTEXT_BELOW = {-50, -60, -70};
    static double[] WINDOW_BELOW = {-40, -50, -60};
    static List<PeriodDef> PERIODS = List.of(
            new PeriodDef("hossa", YearMonth.of(2022, 7), YearMonth.of(2025, 11)),
            new PeriodDef("2022-07..2023", YearMonth.of(2022, 7), YearMonth.of(2024, 1)),
            new PeriodDef("2024..2025-10", YearMonth.of(2024, 1), YearMonth.of(2025, 11)));
    static ZonedDateTime SIM_FROM = ZonedDateTime.of(2022, 6, 15, 0, 0, 0, 0, ZoneOffset.UTC);

    record Row(String triple, double contextBelow, double windowBelow, double[] over, int[] buys) {}

    public static void main(String[] args) throws Exception {
        // args: [sell] [binance] [triples,…] — selling runs the same rule on mirrored candles; its thresholds are
        // mirrored too (−40 means wt1 above +40), the contexts reach D3 (the sell research found D1 best)
        List<String> a = new ArrayList<>(List.of(args));
        boolean sell = a.remove("sell");
        boolean binance = a.remove("binance");
        boolean tao = a.remove("tao");
        // wider cloud heights for the chosen triples: buying −30…−80 / −30…−70, selling +20…+70 / +20…+60
        boolean wide = a.remove("wide");
        java.util.Set<String> only = a.isEmpty() ? null : java.util.Set.of(a.getFirst().split(","));
        if (sell) {
            CONTEXT = List.of("H4", "H8", "H12", "D1", "D2", "D3");
            CONTEXT_BELOW = new double[]{-30, -40, -50};
            WINDOW_BELOW = new double[]{-30, -40, -50};
        }
        if (binance) {
            PERIODS = List.of(
                    new PeriodDef("2018-19", YearMonth.of(2018, 1), YearMonth.of(2020, 1)),
                    new PeriodDef("2020-21", YearMonth.of(2020, 1), YearMonth.of(2022, 1)),
                    new PeriodDef("2022-01..06", YearMonth.of(2022, 1), YearMonth.of(2022, 7)));
            SIM_FROM = ZonedDateTime.of(2017, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        }
        if (wide) {
            CONTEXT_BELOW = sell ? new double[]{-20, -30, -40, -50, -60, -70} : new double[]{-30, -40, -50, -60, -70, -80};
            WINDOW_BELOW = sell ? new double[]{-20, -30, -40, -50, -60} : new double[]{-30, -40, -50, -60, -70};
        }
        if (tao) {
            PERIODS = List.of(
                    new PeriodDef("2023-11..2026-11", YearMonth.of(2023, 11), YearMonth.of(2026, 12)),
                    new PeriodDef("wybór 2023-11..2025-04", YearMonth.of(2023, 11), YearMonth.of(2025, 5)),
                    new PeriodDef("spr. 2025-05..2026-11", YearMonth.of(2025, 5), YearMonth.of(2026, 12)));
            SIM_FROM = ZonedDateTime.of(2023, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        }
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(
                Path.of(tao ? "data/tao_m5.csv" : binance ? "data/binance/btcusdt_m5.csv" : "data/btc_m5.csv"),
                new Symbol(tao ? "TAOBUSD" : "BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> bars = new LinkedHashMap<>();
        TF.forEach((name, d) -> bars.put(name, sell ? SignalMirror.bars(bars(m5, d)) : bars(m5, d)));
        List<Candle> d1 = scorer(CandleResampler.resample(m5, Timeframe.D1));
        List<Candle> h1 = scorer(CandleResampler.resample(m5, Timeframe.H1));
        AccumulationScorer scorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)),
                sell ? SignalMirror.candles(d1) : d1, sell ? SignalMirror.candles(h1) : h1);
        double[] closes = m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray();
        RandomBaseline random = new RandomBaseline(
                m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                sell ? SignalMirror.prices(closes) : closes);

        List<Row> rows = new ArrayList<>();
        long started = System.currentTimeMillis();
        for (String e : ENTRY) {
            for (String w : WINDOW) {
                for (String c : CONTEXT) {
                    if (TF.get(e).compareTo(TF.get(w)) >= 0 || TF.get(w).compareTo(TF.get(c)) >= 0
                            || only != null && !only.contains(c + ">" + w + ">" + e)) {
                        continue;
                    }
                    for (double cb : CONTEXT_BELOW) {
                        for (double wb : WINDOW_BELOW) {
                            Result r = new MomentumAccumulationSimulator(new Config(cb, wb, 1, 3))
                                    .run(bars.get(e), bars.get(w), bars.get(c));
                            List<Signal> signals = r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
                            double[] over = new double[PERIODS.size()];
                            int[] buys = new int[PERIODS.size()];
                            for (int i = 0; i < PERIODS.size(); i++) {
                                PeriodDef p = PERIODS.get(i);
                                Score s = scorer.score(signals, p.from(), p.toExclusive());
                                double[] edges = random.edges(scorer, signals, p.from(), p.toExclusive(), 1000, 20261212L);
                                over[i] = s.edgePct() - RandomBaseline.median(edges);
                                buys[i] = s.signals();
                            }
                            rows.add(new Row(c + ">" + w + ">" + e, cb, wb, over, buys));
                        }
                    }
                }
            }
            log.info("entry {} done, {} rows, {} s", e, rows.size(), (System.currentTimeMillis() - started) / 1000);
        }

        StringBuilder csv = new StringBuilder("triple;context_below;window_below");
        PERIODS.forEach(p -> csv.append(';').append(p.name()).append("_buys;").append(p.name()).append("_over_random"));
        csv.append('\n');
        rows.forEach(r -> {
            csv.append(r.triple()).append(';').append(r.contextBelow()).append(';').append(r.windowBelow());
            for (int i = 0; i < PERIODS.size(); i++) {
                csv.append(';').append(r.buys()[i]).append(';').append(String.format(Locale.ROOT, "%.2f", r.over()[i]));
            }
            csv.append('\n');
        });
        Path out = Path.of("output/" + (tao ? "tao" : "btc") + "_accumulation_timeframes" + (sell ? "_sell" : "")
                + (binance ? "_binance" : "") + (wide ? "_wide" : "") + ".csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, csv);

        // per triple: the mean over its 9 thresholds (the plateau), the best pair, how many pairs beat random in both halves
        Map<String, List<Row>> byTriple = new LinkedHashMap<>();
        rows.forEach(r -> byTriple.computeIfAbsent(r.triple(), k -> new ArrayList<>()).add(r));
        record Summary(String triple, double mean, double meanA, double meanB, Row best, int bothPositive, double buysPerMonth) {}
        List<Summary> summaries = new ArrayList<>();
        byTriple.forEach((t, list) -> {
            Row best = list.stream().max(Comparator.comparingDouble(r -> r.over()[0])).orElseThrow();
            summaries.add(new Summary(t, list.stream().mapToDouble(r -> r.over()[0]).average().orElse(Double.NaN),
                    list.stream().mapToDouble(r -> r.over()[1]).average().orElse(Double.NaN),
                    list.stream().mapToDouble(r -> r.over()[2]).average().orElse(Double.NaN), best,
                    (int) list.stream().filter(r -> r.over()[1] > 0 && r.over()[2] > 0).count(),
                    list.stream().mapToInt(r -> r.buys()[0]).average().orElse(0)
                            / PERIODS.getFirst().from().until(PERIODS.getFirst().toExclusive(), java.time.temporal.ChronoUnit.MONTHS)));
        });
        summaries.sort(Comparator.comparingDouble(Summary::mean).reversed());
        System.out.println("trójka            | średnio 9 progów: " + String.join("  ", PERIODS.stream().map(PeriodDef::name).toList())
                + " | 2. i 3. okres > 0 | zakupy/mies (1. okres) | najlepsze progi (1. okres)");
        for (Summary s : summaries) {
            System.out.printf(Locale.ROOT, "%-17s |               %+6.2f   %+6.2f    %+6.2f   |      %d/9        |   %4.1f      | %.0f/%.0f %+6.2f (%d zakupów)%n",
                    s.triple(), s.mean(), s.meanA(), s.meanB(), s.bothPositive(), s.buysPerMonth(),
                    s.best().contextBelow(), s.best().windowBelow(), s.best().over()[0], s.best().buys()[0]);
        }
        log.info("Written {}", out);
    }

    /** Candles of {@code d} built from M5 (UTC buckets from the epoch), with WaveTrend, from {@link #SIM_FROM}. */
    public static List<Bar> bars(List<PriceCandle> m5, Duration d) {
        long size = d.toMillis();
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        List<Bar> out = new ArrayList<>();
        long bucket = Long.MIN_VALUE;
        double h = 0;
        double l = 0;
        double c = 0;
        for (PriceCandle k : m5) {
            long t = k.openTime().toInstant().toEpochMilli();
            long b = Math.floorDiv(t, size) * size;
            if (b != bucket) {
                if (bucket != Long.MIN_VALUE) {
                    out.add(bar(wt, bucket, size, h, l, c));
                }
                bucket = b;
                h = k.high().doubleValue();
                l = k.low().doubleValue();
            } else {
                h = Math.max(h, k.high().doubleValue());
                l = Math.min(l, k.low().doubleValue());
            }
            c = k.close().doubleValue();
        }
        // the last bucket may be unfinished: left out
        return out.stream().filter(x -> !x.closeTime().isBefore(SIM_FROM)).toList();
    }

    private static Bar bar(WaveTrendIndicator wt, long bucket, long size, double h, double l, double c) {
        BigDecimal hlc3 = BigDecimal.valueOf(h).add(BigDecimal.valueOf(l)).add(BigDecimal.valueOf(c))
                .divide(BigDecimal.valueOf(3), 8, RoundingMode.HALF_UP);
        WaveTrendIndicator.WaveTrendResult w = wt.next(hlc3);
        ZonedDateTime open = Instant.ofEpochMilli(bucket).atZone(ZoneOffset.UTC);
        return new Bar(open, open.plus(Duration.ofMillis(size)), h, l, c, w.wt1(), w.wt2(), w.crossUp(), w.crossDown());
    }

    private static List<Candle> scorer(List<PriceCandle> list) {
        return list.stream().map(k -> new Candle(k.openTime().toInstant(), k.closeTime().toInstant(),
                k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }
}
