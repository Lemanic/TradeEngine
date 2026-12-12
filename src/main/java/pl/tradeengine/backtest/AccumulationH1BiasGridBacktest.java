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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The best thresholds with an H1 context ({@code docs/momentum-accumulation-research.md} 3.24), the bias of
 * mastermind's "daily setups": window M10/M15/M20/M30, entry M5 (and M10 under M20/M30), context and window −30…−70
 * in steps of 10, spacing 0 or 1%, buying and selling (mirrored). Chosen on 2023–24, checked on 2025-01 → 2026-11, as
 * the first grid. Score: over the median of 200 random sets, the packet scaled to the variant's own monthly count.
 * Ranked by the plateau (mean of the variant and its threshold neighbours ±10 on the in-sample), not the spike.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationH1BiasGridBacktest</pre>
 */
public class AccumulationH1BiasGridBacktest {

    static final YearMonth IS_FROM = YearMonth.of(2023, 1);
    static final YearMonth IS_TO = YearMonth.of(2025, 1);
    static final YearMonth OOS_FROM = YearMonth.of(2025, 1);
    static final YearMonth OOS_TO = YearMonth.of(2026, 12);
    static final int RUNS = 200;
    static final double[] LEVELS = {-30, -40, -50, -60, -70};

    record Variant(String side, String window, String entry, double context, double windowThr, double spacing) {
        String name() {
            return String.format(Locale.ROOT, "H1>%s>%s %+.0f/%+.0f odstęp %.0f%%", window, entry,
                    side.equals("sell") ? -context : context, side.equals("sell") ? -windowThr : windowThr, spacing);
        }

        String key() {
            return side + window + entry + spacing;
        }
    }

    record Row(Variant v, double alertsIs, double alertsOos, double is, double oos, double plateau) {}

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> tf = new LinkedHashMap<>();
        for (var e : List.of(Map.entry("M5", 5), Map.entry("M10", 10), Map.entry("M15", 15), Map.entry("M20", 20), Map.entry("M30", 30), Map.entry("H1", 60))) {
            tf.put(e.getKey(), AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(e.getValue())));
        }
        Map<String, List<Bar>> mirrored = new LinkedHashMap<>();
        tf.forEach((k, v) -> mirrored.put(k, SignalMirror.bars(v)));
        List<Candle> d1 = scorer(CandleResampler.resample(m5, Timeframe.D1));
        List<Candle> h1 = scorer(CandleResampler.resample(m5, Timeframe.H1));
        double[] closes = m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray();
        long[] times = m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray();
        Map<String, RandomBaseline> random = Map.of("buy", new RandomBaseline(times, closes), "sell", new RandomBaseline(times, SignalMirror.prices(closes)));
        Map<String, List<Candle>[]> scoreData = Map.of("buy", new List[]{d1, h1}, "sell", new List[]{SignalMirror.candles(d1), SignalMirror.candles(h1)});

        String[][] pairs = {{"M10", "M5"}, {"M15", "M5"}, {"M20", "M5"}, {"M30", "M5"}, {"M20", "M10"}, {"M30", "M10"}};
        List<Row> rows = new ArrayList<>();
        for (String side : List.of("buy", "sell")) {
            Map<String, List<Bar>> bars = side.equals("buy") ? tf : mirrored;
            for (String[] p : pairs) {
                for (double spacing : new double[]{0, 1}) {
                    for (double c : LEVELS) {
                        for (double w : LEVELS) {
                            Variant v = new Variant(side, p[0], p[1], c, w, spacing);
                            List<Signal> s = new MomentumAccumulationSimulator(new Config(c, w, spacing, 3))
                                    .run(bars.get(p[1]), bars.get(p[0]), bars.get("H1")).buys().stream()
                                    .map(b -> new Signal(b.time().toInstant(), b.price())).toList();
                            double aIs = AccumulationMastermindTimeframesBacktest.perMonthAvg(s, IS_FROM, IS_TO);
                            double aOos = AccumulationMastermindTimeframesBacktest.perMonthAvg(s, OOS_FROM, OOS_TO);
                            double is = over(s, aIs, IS_FROM, IS_TO, scoreData.get(side), random.get(side));
                            double oos = over(s, aOos, OOS_FROM, OOS_TO, scoreData.get(side), random.get(side));
                            rows.add(new Row(v, aIs, aOos, is, oos, Double.NaN));
                        }
                    }
                    System.out.printf("%s H1>%s>%s odstęp %.0f%% policzone%n", side, p[0], p[1], spacing);
                }
            }
        }
        // the plateau: mean in-sample score of the variant and its threshold neighbours (±10) of the same family
        List<Row> withPlateau = new ArrayList<>();
        for (Row r : rows) {
            double sum = 0;
            int n = 0;
            for (Row o : rows) {
                if (o.v().key().equals(r.v().key()) && Math.abs(o.v().context() - r.v().context()) <= 10
                        && Math.abs(o.v().windowThr() - r.v().windowThr()) <= 10 && !Double.isNaN(o.is())) {
                    sum += o.is();
                    n++;
                }
            }
            withPlateau.add(new Row(r.v(), r.alertsIs(), r.alertsOos(), r.is(), r.oos(), sum / n));
        }

        StringBuilder csv = new StringBuilder("side,window,entry,context,window_thr,spacing,alerts_is,alerts_oos,is_pp,oos_pp,plateau_is_pp\n");
        for (Row r : withPlateau) {
            Variant v = r.v();
            csv.append(String.format(Locale.ROOT, "%s,%s,%s,%.0f,%.0f,%.0f,%.2f,%.2f,%.3f,%.3f,%.3f%n", v.side(), v.window(), v.entry(),
                    v.context(), v.windowThr(), v.spacing(), r.alertsIs(), r.alertsOos(), r.is(), r.oos(), r.plateau()));
        }
        Path out = Path.of("output/btc_accumulation_h1_bias_grid.csv");
        Files.writeString(out, csv);

        for (String side : List.of("buy", "sell")) {
            System.out.println("\n══ " + (side.equals("buy") ? "ZAKUP" : "SPRZEDAŻ") + ": 15 najlepszych płaskowyżów (IS 2023–24) ══");
            System.out.println("wariant                              | alerty/mies. IS / OOS | IS pp | płaskowyż IS | OOS pp");
            withPlateau.stream().filter(r -> r.v().side().equals(side)).sorted(Comparator.comparingDouble(Row::plateau).reversed()).limit(15)
                    .forEach(r -> System.out.printf(Locale.ROOT, "%-36s | %5.1f / %5.1f         | %+5.2f | %+5.2f        | %+5.2f%n",
                            r.v().name(), r.alertsIs(), r.alertsOos(), r.is(), r.plateau(), r.oos()));
            System.out.println("rodziny (średnio 25 progów): okno>wejście odstęp | alerty/mies. | IS | OOS | wariantów na plusie OOS");
            for (String[] p : pairs) {
                for (double spacing : new double[]{0, 1}) {
                    List<Row> fam = withPlateau.stream().filter(r -> r.v().side().equals(side) && r.v().window().equals(p[0])
                            && r.v().entry().equals(p[1]) && r.v().spacing() == spacing).toList();
                    System.out.printf(Locale.ROOT, "  H1>%s>%s %.0f%%  | %5.1f | %+5.2f | %+5.2f | %d/25%n", p[0], p[1], spacing,
                            fam.stream().mapToDouble(Row::alertsIs).average().orElse(0), fam.stream().mapToDouble(Row::is).average().orElse(0),
                            fam.stream().mapToDouble(Row::oos).average().orElse(0), fam.stream().filter(r -> r.oos() > 0).count());
                }
            }
            double[] isArr = withPlateau.stream().filter(r -> r.v().side().equals(side)).mapToDouble(Row::is).toArray();
            double[] oosArr = withPlateau.stream().filter(r -> r.v().side().equals(side)).mapToDouble(Row::oos).toArray();
            System.out.printf(Locale.ROOT, "korelacja IS→OOS po wszystkich %d wariantach: %.2f%n", isArr.length,
                    AccumulationMonthlyOptimaBacktest.corr(isArr, oosArr));
        }
        System.out.println("zapisano " + out);
    }

    static double over(List<Signal> s, double perMonth, YearMonth from, YearMonth to, List<Candle>[] data, RandomBaseline random) {
        AccumulationScorer scorer = new AccumulationScorer(new Settings(1000, Math.max(4, (int) Math.round(perMonth)), Duration.ofDays(90)), data[0], data[1]);
        var score = scorer.score(s, from, to);
        if (score.signals() < 1) {
            return Double.NaN;
        }
        return score.edgePct() - RandomBaseline.median(random.edges(scorer, s, from, to, RUNS, 20261212L));
    }

    private static List<Candle> scorer(List<PriceCandle> list) {
        return list.stream().map(k -> new Candle(k.openTime().toInstant(), k.closeTime().toInstant(),
                k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }
}
