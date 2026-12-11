package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.accumulation.AccumulationScorer;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Score;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
import pl.tradeengine.backtest.accumulation.RandomBaseline;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.util.PriceCandleUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Parameter grid of the momentum accumulation, scored the same way for every variant so the variants
 * can be ranked honestly. Protocol (fixed before the first run):
 * <ol>
 *     <li>every ordered triple context &gt; window &gt; entry from {D1, H4, H1, M15, M5} (all built from
 *     one M5 file) × context and window thresholds {-30 … -70};</li>
 *     <li>main score: the edge over DCA with the same monthly budget ({@link AccumulationScorer}) minus the
 *     median edge of random buys with the same monthly counts — timing alone, see
 *     {@link PeriodResult#overRandomPts()};</li>
 *     <li>ranked on the in-sample period only; the out-of-sample period is reported for the in-sample
 *     top {@value #FINALISTS} (non-spike) plus the current H4/H1/M5 -50/-60;</li>
 *     <li>every period also gets the percentile against {@value #RANDOM_RUNS} random variants with the
 *     same monthly buy counts, and a variant whose threshold neighbours score less than half of it is
 *     flagged as a spike;</li>
 *     <li>fewer than {@value #MIN_CYCLES} in-sample cycles: not ranked.</li>
 * </ol>
 *
 * <p>Usage: {@code AccumulationGridBacktest [asset|csvPath]}; default {@code btc} = {@code data/btc_m5.csv}.
 * Writes {@code output/<name>_accumulation_grid.csv} and Pine markers of the finalists.
 */
@Slf4j
public class AccumulationGridBacktest {

    static final int WARM_UP = 200;
    static final int RANDOM_RUNS = 1000;
    static final long SEED = 20261211L;
    static final int MIN_CYCLES = 20;
    static final int FINALISTS = 5;
    static final double[] THRESHOLDS = {-30, -40, -50, -60, -70};
    static final List<Timeframe> POOL = List.of(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15, Timeframe.M5);
    static final Settings BUDGET = new Settings(1000, 4, Duration.ofDays(90));
    static final double MIN_DROP_PCT = 1;
    static final int CONTEXT_BARS_AFTER_TROUGH = 3;

    record PeriodDef(String name, YearMonth from, YearMonth toExclusive) {}

    static final PeriodDef IS = new PeriodDef("IS", YearMonth.of(2023, 1), YearMonth.of(2025, 1));
    static final PeriodDef OOS = new PeriodDef("OOS", YearMonth.of(2025, 1), YearMonth.of(2026, 11));

    record Variant(Timeframe context, Timeframe window, Timeframe entry, double contextBelow, double windowBelow) {
        String triple() {
            return context + ">" + window + ">" + entry;
        }

        String label() {
            return String.format(Locale.ROOT, "%s %.0f/%.0f", triple(), contextBelow, windowBelow);
        }

        Config config() {
            return new Config(contextBelow, windowBelow, MIN_DROP_PCT, CONTEXT_BARS_AFTER_TROUGH);
        }
    }

    /**
     * {@code overRandomPts} — the edge minus the median edge of random buys with the same monthly counts:
     * the timing skill alone. The raw edge also rewards spending the budget fast (in a rising market
     * money that waits costs), which random buys at the same frequency share and this cancels out.
     */
    record PeriodResult(Score score, int cycles, double randomPercentile, double randomMedian, double[] randomEdges) {
        double overRandomPts() {
            return score.edgePct() - randomMedian;
        }
    }

    static final class Row {
        final Variant variant;
        final Result result;
        final Map<String, PeriodResult> periods = new java.util.LinkedHashMap<>();
        boolean spike;

        Row(Variant variant, Result result) {
            this.variant = variant;
            this.result = result;
        }

        PeriodResult is() {
            return periods.get(IS.name());
        }

        PeriodResult oos() {
            return periods.get(OOS.name());
        }
    }

    public static void main(String[] args) throws Exception {
        String arg = args.length > 0 ? args[0] : "btc";
        Path file = arg.endsWith(".csv") ? Paths.get(arg) : Paths.get("data/" + arg.toLowerCase(Locale.ROOT) + "_m5.csv");
        String name = file.getFileName().toString().replace(".csv", "").replace("_m5", "");

        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(file, new Symbol(name.toUpperCase(Locale.ROOT)), Timeframe.M5);
        Map<Timeframe, List<PriceCandle>> candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5);
        for (Timeframe tf : POOL) {
            if (tf != Timeframe.M5) {
                candles.put(tf, CandleResampler.resample(m5, tf));
            }
        }
        // Same simulation start as MomentumAccumulationBacktest, so its H4/H1/M5 run is reproduced exactly.
        ZonedDateTime from = candles.get(Timeframe.H4).get(WARM_UP).closeTime();
        Map<Timeframe, List<Bar>> bars = new EnumMap<>(Timeframe.class);
        candles.forEach((tf, list) -> bars.put(tf, bars(list, from)));

        AccumulationScorer scorer = new AccumulationScorer(BUDGET, scorerCandles(candles.get(Timeframe.D1)),
                scorerCandles(candles.get(Timeframe.H1)));
        RandomBaseline random = new RandomBaseline(
                m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray());

        List<Row> rows = new ArrayList<>();
        long started = System.currentTimeMillis();
        for (Variant v : variants()) {
            Result r = new MomentumAccumulationSimulator(v.config())
                    .run(bars.get(v.entry()), bars.get(v.window()), bars.get(v.context()));
            Row row = new Row(v, r);
            List<Signal> signals = r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
            for (PeriodDef p : List.of(IS, OOS)) {
                Score score = scorer.score(signals, p.from(), p.toExclusive());
                double[] edges = random.edges(scorer, signals, p.from(), p.toExclusive(), RANDOM_RUNS, SEED);
                row.periods.put(p.name(), new PeriodResult(score, cyclesIn(r, p),
                        RandomBaseline.percentile(score.edgePct(), edges), RandomBaseline.median(edges), edges));
            }
            rows.add(row);
        }
        flagSpikes(rows);
        log.info("Grid of {} variants scored in {} s", rows.size(), (System.currentTimeMillis() - started) / 1000);

        Path csv = Paths.get("output/" + name + "_accumulation_grid.csv");
        Files.createDirectories(csv.getParent());
        writeCsv(csv, rows);
        List<Row> finalists = report(name, rows);
        exportFinalists(name, finalists);
        writeDetails(Paths.get("output/" + name + "_accumulation_grid_details.json"), finalists, current(rows),
                candles.get(Timeframe.D1));
    }

    static Row current(List<Row> rows) {
        return rows.stream().filter(r -> r.variant.context() == Timeframe.H4 && r.variant.window() == Timeframe.H1
                && r.variant.entry() == Timeframe.M5 && r.variant.contextBelow() == -50 && r.variant.windowBelow() == -60)
                .findFirst().orElseThrow();
    }

    static List<Variant> variants() {
        List<Variant> out = new ArrayList<>();
        for (int c = 0; c < POOL.size(); c++) {
            for (int w = c + 1; w < POOL.size(); w++) {
                for (int e = w + 1; e < POOL.size(); e++) {
                    for (double cb : THRESHOLDS) {
                        for (double wb : THRESHOLDS) {
                            out.add(new Variant(POOL.get(c), POOL.get(w), POOL.get(e), cb, wb));
                        }
                    }
                }
            }
        }
        return out;
    }

    private static int cyclesIn(Result r, PeriodDef p) {
        Instant a = p.from().atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        Instant b = p.toExclusive().atDay(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
        return (int) r.cycles().stream().map(Cycle::start).map(ZonedDateTime::toInstant)
                .filter(t -> !t.isBefore(a) && t.isBefore(b)).count();
    }

    /** In-sample spike: positive edge over random, but the threshold neighbours (±10, same triple) average under half of it. */
    private static void flagSpikes(List<Row> rows) {
        Map<String, Row> byKey = rows.stream().collect(Collectors.toMap(r -> key(r.variant), r -> r));
        for (Row row : rows) {
            double edge = row.is().overRandomPts();
            if (!(edge > 0)) {
                continue;
            }
            Variant v = row.variant;
            double sum = 0;
            int n = 0;
            for (double[] d : new double[][]{{10, 0}, {-10, 0}, {0, 10}, {0, -10}}) {
                Row nb = byKey.get(key(new Variant(v.context(), v.window(), v.entry(),
                        v.contextBelow() + d[0], v.windowBelow() + d[1])));
                if (nb != null && !Double.isNaN(nb.is().overRandomPts())) {
                    sum += nb.is().overRandomPts();
                    n++;
                }
            }
            row.spike = n > 0 && sum / n < edge / 2;
        }
    }

    private static String key(Variant v) {
        return v.triple() + "|" + Math.round(v.contextBelow()) + "|" + Math.round(v.windowBelow());
    }

    private static List<Row> report(String name, List<Row> rows) {
        List<Row> ranked = rows.stream()
                .filter(r -> r.is().cycles() >= MIN_CYCLES && !Double.isNaN(r.is().overRandomPts()))
                .sorted(Comparator.comparingDouble((Row r) -> r.is().overRandomPts()).reversed())
                .toList();
        Row current = current(rows);
        List<Row> finalists = ranked.stream().filter(r -> !r.spike).limit(FINALISTS).collect(Collectors.toCollection(ArrayList::new));

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ SIATKA AKUMULACJI · %s · %d wariantów · IS %s–%s, OOS %s–%s ══%n",
                name.toUpperCase(Locale.ROOT), rows.size(), IS.from(), IS.toExclusive().minusMonths(1),
                OOS.from(), OOS.toExclusive().minusMonths(1)));
        s.append(String.format(Locale.ROOT, "budżet %.0f USD/mies., pakiet 1/%d, zamiatanie po %d dniach; ranking tylko na IS, po przewadze nad losowymi; "
                        + "min. %d cykli w IS (spełnia %d)%n",
                BUDGET.monthlyBudget(), BUDGET.packetsPerMonth(), BUDGET.sweepAfter().toDays(), MIN_CYCLES, ranked.size()));
        s.append(String.format(Locale.ROOT, "kontrola: obecny wariant H4>H1>M5 -50/-60 ma %d zakupów w całym okresie; "
                        + "losowe warianty: mediana przewagi IS %+.2f%%, OOS %+.2f%%%n",
                current.result.buys().size(), current.is().randomMedian(), current.oos().randomMedian()));

        s.append("\nTOP 10 NA IS\n");
        header(s, false);
        ranked.stream().limit(10).forEach(r -> line(s, r, r.is(), false));

        s.append(String.format(Locale.ROOT, "%nFINALIŚCI NA OOS (top %d z IS bez szpilek + obecny)%n", FINALISTS));
        header(s, true);
        List<Row> shown = new ArrayList<>(finalists);
        if (!shown.contains(current)) {
            shown.add(current);
        }
        for (Row r : shown) {
            line(s, r, r.is(), true);
            line(s, r, r.oos(), true);
        }
        log.info(s.toString());
        return finalists;
    }

    private static void header(StringBuilder s, boolean withPeriod) {
        s.append(String.format(Locale.ROOT, "%-22s %-4s %6s %6s %8s %7s %6s %6s %6s %7s %7s %7s  %s%n",
                "wariant", withPeriod ? "okr." : "", "cykle", "sygn.", "nad los.", "przew.", "zamiat", "los.%", "poz30",
                "nadw7", "nadw30", "nadw90", "przewaga rok po roku"));
    }

    private static void line(StringBuilder s, Row r, PeriodResult p, boolean withPeriod) {
        Score sc = p.score();
        String years = sc.edgePctByYear().entrySet().stream()
                .map(e -> String.format(Locale.ROOT, "%d %+.1f", e.getKey(), e.getValue()))
                .collect(Collectors.joining("  "));
        s.append(String.format(Locale.ROOT, "%-22s %-4s %6d %6d %+7.2fpp %+6.2f%% %5.0f%% %6.0f %5.0f%% %+6.1f%% %+6.1f%% %+6.1f%%  %s%s%n",
                r.variant.label(), withPeriod ? (p == r.is() ? "IS" : "OOS") : "", p.cycles(), sc.signals(),
                p.overRandomPts(), sc.edgePct(), sc.sweptPct(), p.randomPercentile(), sc.position30Pct(),
                sc.excess7Pct(), sc.excess30Pct(), sc.excess90Pct(), years, r.spike ? "  [szpilka]" : ""));
    }

    private static void writeCsv(Path out, List<Row> rows) throws java.io.IOException {
        List<String> lines = new ArrayList<>();
        lines.add("context,window,entry,context_below,window_below,period,cycles,signals,missed,edge_pct,avg_price,"
                + "dca_avg_price,swept_pct,random_percentile,random_median_pct,over_random_pts,position7_pct,position30_pct,"
                + "drawdown30_pct,excess7_pct,excess30_pct,excess90_pct,spike_is,edge_by_year");
        for (Row r : rows) {
            for (Map.Entry<String, PeriodResult> e : r.periods.entrySet()) {
                Score sc = e.getValue().score();
                String years = sc.edgePctByYear().entrySet().stream()
                        .map(y -> String.format(Locale.ROOT, "%d:%.2f", y.getKey(), y.getValue()))
                        .collect(Collectors.joining(" "));
                lines.add(String.format(Locale.ROOT,
                        "%s,%s,%s,%.0f,%.0f,%s,%d,%d,%d,%.3f,%.2f,%.2f,%.1f,%.1f,%.3f,%.3f,%.1f,%.1f,%.2f,%.2f,%.2f,%.2f,%s,%s",
                        r.variant.context(), r.variant.window(), r.variant.entry(), r.variant.contextBelow(),
                        r.variant.windowBelow(), e.getKey(), e.getValue().cycles(), sc.signals(), sc.missedSignals(),
                        sc.edgePct(), sc.avgPrice(), sc.dcaAvgPrice(), sc.sweptPct(), e.getValue().randomPercentile(),
                        e.getValue().randomMedian(), e.getValue().overRandomPts(), sc.position7Pct(), sc.position30Pct(), sc.drawdown30Pct(),
                        sc.excess7Pct(), sc.excess30Pct(), sc.excess90Pct(), r.spike, years));
            }
        }
        Files.write(out, lines);
        log.info("Grid written to {}", out);
    }

    private static void exportFinalists(String name, List<Row> finalists) throws java.io.IOException {
        AccumulationPineExporter exporter = new AccumulationPineExporter();
        for (int i = 0; i < finalists.size(); i++) {
            Row r = finalists.get(i);
            Variant v = r.variant;
            String slug = String.format(Locale.ROOT, "%s_%s_%s_%.0f_%.0f", v.context(), v.window(), v.entry(),
                    -v.contextBelow(), -v.windowBelow()).toLowerCase(Locale.ROOT);
            exporter.export(r.result.cycles(), v.config(),
                    new AccumulationPineExporter.Layers(v.context().name(), v.window().name(), v.entry().name()),
                    String.format(Locale.ROOT, "%s siatka #%d %s", name.toUpperCase(Locale.ROOT), i + 1, v.label()),
                    statsRows(r),
                    Paths.get("output/" + name + "_grid_top" + (i + 1) + "_" + slug + ".pine"));
        }
    }

    /** Scores of the run for the Pine table; no apostrophes, the values go into single-quoted Pine strings. */
    private static List<String[]> statsRows(Row r) {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"Reguły", String.format(Locale.ROOT, "%s<%.0f, %s<%.0f, dołek %s, %.0f%% niżej, %d św. po dołku",
                r.variant.context(), r.variant.contextBelow(), r.variant.window(), r.variant.windowBelow(),
                r.variant.entry(), MIN_DROP_PCT, CONTEXT_BARS_AFTER_TROUGH)});
        for (PeriodDef p : List.of(IS, OOS)) {
            PeriodResult pr = r.periods.get(p.name());
            String span = p.from() + "–" + p.toExclusive().minusMonths(1);
            out.add(new String[]{p.name() + " " + span, String.format(Locale.ROOT, "%d cykli, %d zakupów",
                    pr.cycles(), pr.score().signals())});
            out.add(new String[]{"  przewaga nad DCA", String.format(Locale.ROOT, "%+.2f%% (losowe %+.2f%%)",
                    pr.score().edgePct(), pr.randomMedian())});
            out.add(new String[]{"  nad losowymi", String.format(Locale.ROOT, "%+.2f pp, lepszy od %.0f%% losowych",
                    pr.overRandomPts(), pr.randomPercentile())});
        }
        return out;
    }

    /** Everything the HTML report draws that the CSV does not hold, from this very run. */
    private static void writeDetails(Path out, List<Row> finalists, Row current, List<PriceCandle> d1) throws java.io.IOException {
        Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("periods", List.of(
                Map.of("name", IS.name(), "from", IS.from().toString(), "toExclusive", IS.toExclusive().toString()),
                Map.of("name", OOS.name(), "from", OOS.from().toString(), "toExclusive", OOS.toExclusive().toString())));
        root.put("budget", Map.of("monthlyUsd", BUDGET.monthlyBudget(), "packetsPerMonth", BUDGET.packetsPerMonth(),
                "sweepDays", BUDGET.sweepAfter().toDays(), "randomRuns", RANDOM_RUNS, "seed", SEED));
        root.put("d1", d1.stream().map(c -> List.of(c.openTime().toInstant().toEpochMilli(), c.close().doubleValue())).toList());
        List<Map<String, Object>> variants = new ArrayList<>();
        List<Row> all = new ArrayList<>(finalists);
        if (!all.contains(current)) {
            all.add(current);
        }
        for (Row r : all) {
            Map<String, Object> v = new java.util.LinkedHashMap<>();
            v.put("label", r.variant.label());
            v.put("role", r == current ? "current" : "finalist" + (finalists.indexOf(r) + 1));
            v.put("context", r.variant.context().name());
            v.put("window", r.variant.window().name());
            v.put("entry", r.variant.entry().name());
            v.put("contextBelow", r.variant.contextBelow());
            v.put("windowBelow", r.variant.windowBelow());
            Map<String, Object> periods = new java.util.LinkedHashMap<>();
            r.periods.forEach((name, pr) -> periods.put(name, Map.of(
                    "edgePct", pr.score().edgePct(), "randomMedianPct", pr.randomMedian(),
                    "overRandomPts", pr.overRandomPts(), "randomPercentile", pr.randomPercentile(),
                    "signals", pr.score().signals(), "cycles", pr.cycles(), "sweptPct", pr.score().sweptPct(),
                    "randomEdges", pr.randomEdges())));
            v.put("periods", periods);
            v.put("cycles", r.result.cycles().stream().map(c -> java.util.Arrays.asList(
                    c.start().toInstant().toEpochMilli(),
                    c.end() == null ? null : c.end().toInstant().toEpochMilli(), c.buys().size())).toList());
            v.put("buys", r.result.buys().stream().map(b -> List.of(
                    b.time().toInstant().toEpochMilli(), b.price(), b.cycle(), b.number())).toList());
            variants.add(v);
        }
        root.put("variants", variants);
        new com.fasterxml.jackson.databind.ObjectMapper().writeValue(out.toFile(), root);
        log.info("Report details written to {}", out);
    }

    /** WaveTrend over the whole series, then only the candles closing at or after {@code from}. */
    private static List<Bar> bars(List<PriceCandle> candles, ZonedDateTime from) {
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        List<Bar> out = new ArrayList<>();
        for (PriceCandle c : candles) {
            WaveTrendIndicator.WaveTrendResult w = wt.next(PriceCandleUtils.hlc3(c));
            if (!c.closeTime().isBefore(from)) {
                out.add(new Bar(c.openTime(), c.closeTime(), c.high().doubleValue(), c.low().doubleValue(),
                        c.close().doubleValue(), w.wt1(), w.wt2(), w.crossUp(), w.crossDown()));
            }
        }
        return out;
    }

    private static List<Candle> scorerCandles(List<PriceCandle> candles) {
        return candles.stream().map(c -> new Candle(c.openTime().toInstant(), c.closeTime().toInstant(),
                c.high().doubleValue(), c.low().doubleValue(), c.close().doubleValue())).toList();
    }
}
