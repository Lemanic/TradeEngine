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
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Filters on top of the production buy rule H4 &gt; M15 &gt; M5 −60/−50 ({@code docs/momentum-accumulation-research.md}
 * part 3.12): a light higher-timeframe bias (wt1 of H8 … W1 below or above a level) and the spacing between the buys
 * of a cycle (fixed % or k × ATR(14) of D1). Scored like the grid — the edge over DCA minus the median of 1000 random
 * signal sets with the same monthly counts — on Binance BTCUSDT M5 from 2017, so 2018–2022 is data nothing was chosen
 * on.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationFilterBacktest [-Dexec.args=data/binance/btcusdt_m5.csv]</pre>
 */
public class AccumulationFilterBacktest {

    private static final Logger log = LoggerFactory.getLogger(AccumulationFilterBacktest.class);

    static final List<PeriodDef> PERIODS = List.of(
            new PeriodDef("2018-19", java.time.YearMonth.of(2018, 1), java.time.YearMonth.of(2020, 1)),
            new PeriodDef("2020-21", java.time.YearMonth.of(2020, 1), java.time.YearMonth.of(2022, 1)),
            new PeriodDef("2022", java.time.YearMonth.of(2022, 1), java.time.YearMonth.of(2023, 1)),
            new PeriodDef("2023-24", java.time.YearMonth.of(2023, 1), java.time.YearMonth.of(2025, 1)),
            new PeriodDef("2025-26", java.time.YearMonth.of(2025, 1), java.time.YearMonth.of(2026, 11)));
    /** The first three were never looked at while choosing anything. */
    static final int FRESH = 3;
    static final List<Timeframe> BIAS = List.of(Timeframe.H8, Timeframe.H12, Timeframe.D1, Timeframe.D2, Timeframe.D3, Timeframe.W1);
    static final List<Timeframe> NEEDED = List.of(Timeframe.M15, Timeframe.H1, Timeframe.H4, Timeframe.H8, Timeframe.H12,
            Timeframe.D1, Timeframe.D2, Timeframe.D3, Timeframe.W1);
    static final Config BASE = new Config(-60, -50, 1, 3);
    static final int RUNS = 1000;
    static final long SEED = 20261212L;

    /** One variant: a gate built from the loaded data, and its label. */
    record Variant(String group, String label, Function<Data, Function<Bar, AccumulationRule.Gate>> gate) {}

    record Data(List<PriceCandle> m5, Map<Timeframe, List<Bar>> bars, double[] atrPctD1) {}

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length > 0 ? args[0] : "data/binance/btcusdt_m5.csv");
        Data data = load(file);
        List<Variant> variants = variants();

        List<Candle> d1 = scorerCandles(CandleResampler.resample(data.m5(), Timeframe.D1));
        List<Candle> h1 = scorerCandles(CandleResampler.resample(data.m5(), Timeframe.H1));
        AccumulationScorer scorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)), d1, h1);
        RandomBaseline random = new RandomBaseline(
                data.m5().stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                data.m5().stream().mapToDouble(c -> c.close().doubleValue()).toArray());

        StringBuilder csv = new StringBuilder("group;variant");
        PERIODS.forEach(p -> csv.append(';').append(p.name()).append("_buys;").append(p.name()).append("_over_random"));
        csv.append(";fresh_mean;all_mean;fresh_positive\n");
        StringBuilder table = new StringBuilder();
        double[] baseline = null;
        for (Variant v : variants) {
            Result r = new MomentumAccumulationSimulator(BASE).run(data.bars().get(Timeframe.M5),
                    data.bars().get(Timeframe.M15), data.bars().get(Timeframe.H4), v.gate().apply(data));
            List<Signal> signals = r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
            double[] over = new double[PERIODS.size()];
            int[] buys = new int[PERIODS.size()];
            for (int i = 0; i < PERIODS.size(); i++) {
                PeriodDef p = PERIODS.get(i);
                Score score = scorer.score(signals, p.from(), p.toExclusive());
                double[] edges = random.edges(scorer, signals, p.from(), p.toExclusive(), RUNS, SEED);
                over[i] = score.edgePct() - RandomBaseline.median(edges);
                buys[i] = score.signals();
            }
            if (baseline == null) {
                baseline = over;
            }
            double fresh = mean(over, 0, FRESH);
            double all = mean(over, 0, over.length);
            int positive = 0;
            for (int i = 0; i < FRESH; i++) {
                positive += over[i] > 0 ? 1 : 0;
            }
            csv.append(v.group()).append(';').append(v.label());
            for (int i = 0; i < over.length; i++) {
                csv.append(';').append(buys[i]).append(';').append(String.format(Locale.ROOT, "%.2f", over[i]));
            }
            csv.append(String.format(Locale.ROOT, ";%.2f;%.2f;%d%n", fresh, all, positive));
            table.append(String.format(Locale.ROOT, "%-9s %-26s", v.group(), v.label()));
            for (int i = 0; i < over.length; i++) {
                table.append(String.format(Locale.ROOT, " | %4d %+6.2f", buys[i], over[i]));
            }
            table.append(String.format(Locale.ROOT, " | nowe %+5.2f (%+5.2f vs baza) | wszystkie %+5.2f%n", fresh,
                    fresh - mean(baseline, 0, FRESH), all));
        }
        Path out = Path.of("output/btc_accumulation_filters.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, csv);
        StringBuilder head = new StringBuilder(String.format("%-9s %-26s", "grupa", "wariant"));
        PERIODS.forEach(p -> head.append(String.format(" | %-12s", p.name() + " n/pp")));
        System.out.println(head);
        System.out.print(table);
        log.info("Written {}", out);
    }

    static List<Variant> variants() {
        List<Variant> out = new ArrayList<>();
        out.add(new Variant("baza", "H4>M15>M5 -60/-50, 1%", d -> null));
        for (Timeframe tf : BIAS) {
            for (double level : new double[]{25, 0, -25}) {
                out.add(new Variant("bias <", String.format(Locale.ROOT, "%s wt1 < %+.0f", tf, level),
                        d -> bias(d.bars().get(tf), level, true, 1)));
            }
            for (double level : new double[]{-25, 0, 25}) {
                out.add(new Variant("bias >", String.format(Locale.ROOT, "%s wt1 > %+.0f", tf, level),
                        d -> bias(d.bars().get(tf), level, false, 1)));
            }
        }
        for (double pct : new double[]{0, 2, 3, 5}) {
            out.add(new Variant("odstęp", String.format(Locale.ROOT, "stały %.0f%%", pct), d -> spacing(d, pct, 0)));
        }
        for (double k : new double[]{0.5, 1, 1.5, 2}) {
            out.add(new Variant("odstęp", String.format(Locale.ROOT, "%.1f × ATR D1", k), d -> spacing(d, 0, k)));
        }
        return out;
    }

    /** Open when the last bias bar closed by the entry candle's open has wt1 below (or above) the level. */
    static Function<Bar, AccumulationRule.Gate> bias(List<Bar> biasBars, double level, boolean below, double minDropPct) {
        long[] closes = biasBars.stream().mapToLong(b -> b.closeTime().toInstant().toEpochMilli()).toArray();
        return entry -> {
            int i = lastClosedBy(closes, entry.openTime().toInstant().toEpochMilli());
            if (i < 0) {
                return new AccumulationRule.Gate(false, minDropPct);
            }
            double wt1 = biasBars.get(i).wt1();
            return new AccumulationRule.Gate(below ? wt1 < level : wt1 > level, minDropPct);
        };
    }

    /** Always open; the spacing is a fixed % or k × ATR(14) of D1 in % of the price, from the last closed D1. */
    static Function<Bar, AccumulationRule.Gate> spacing(Data d, double fixedPct, double atrK) {
        List<Bar> d1 = d.bars().get(Timeframe.D1);
        long[] closes = d1.stream().mapToLong(b -> b.closeTime().toInstant().toEpochMilli()).toArray();
        return entry -> {
            if (atrK == 0) {
                return new AccumulationRule.Gate(true, fixedPct);
            }
            int i = lastClosedBy(closes, entry.openTime().toInstant().toEpochMilli());
            double atr = i < 0 || Double.isNaN(d.atrPctD1()[i]) ? 1 : d.atrPctD1()[i];
            return new AccumulationRule.Gate(true, atrK * atr);
        };
    }

    private static int lastClosedBy(long[] closes, long atMs) {
        int lo = 0;
        int hi = closes.length - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (closes[mid] <= atMs) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    static Data load(Path file) throws java.io.IOException {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(file, new Symbol("BTCUSD"), Timeframe.M5);
        Map<Timeframe, List<PriceCandle>> candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5);
        for (Timeframe tf : NEEDED) {
            candles.put(tf, CandleResampler.resample(m5, tf));
        }
        // the slowest layer (W1) needs its warm-up too: start once 30 weekly candles exist
        ZonedDateTime from = candles.get(Timeframe.W1).get(30).closeTime();
        Map<Timeframe, List<Bar>> bars = new EnumMap<>(Timeframe.class);
        candles.forEach((tf, list) -> bars.put(tf, AccumulationGridBacktest.bars(list, from)));
        List<Bar> d1 = bars.get(Timeframe.D1);
        double[] atrPct = new double[d1.size()];
        double atr = Double.NaN;
        for (int i = 0; i < d1.size(); i++) {
            Bar b = d1.get(i);
            double tr = i == 0 ? b.high() - b.low() : Math.max(b.high() - b.low(),
                    Math.max(Math.abs(b.high() - d1.get(i - 1).close()), Math.abs(b.low() - d1.get(i - 1).close())));
            atr = i < 14 ? (Double.isNaN(atr) ? tr : (atr * i + tr) / (i + 1)) : (atr * 13 + tr) / 14;
            atrPct[i] = i < 13 ? Double.NaN : atr / b.close() * 100;
        }
        log.info("Loaded {} M5 candles, simulation from {}", m5.size(), from);
        return new Data(m5, bars, atrPct);
    }

    private static List<Candle> scorerCandles(List<PriceCandle> list) {
        return list.stream().map(c -> new Candle(c.openTime().toInstant(), c.closeTime().toInstant(),
                c.high().doubleValue(), c.low().doubleValue(), c.close().doubleValue())).toList();
    }

    private static double mean(double[] v, int from, int to) {
        double s = 0;
        int n = 0;
        for (int i = from; i < to; i++) {
            if (!Double.isNaN(v[i])) {
                s += v[i];
                n++;
            }
        }
        return n == 0 ? Double.NaN : s / n;
    }
}
