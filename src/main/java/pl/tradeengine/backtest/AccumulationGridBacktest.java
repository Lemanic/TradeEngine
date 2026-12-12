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
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Track;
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
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Parameter grid of the momentum accumulation — or, with {@code sell}, of its mirror image, selling at peaks —
 * scored the same way for every variant so the variants can be ranked honestly. Protocol (fixed before the
 * first run):
 * <ol>
 *     <li>every ordered triple context &gt; window &gt; entry from {D1, H4, H1, M15, M5} (all built from
 *     one M5 file) × context and window thresholds: {-30 … -70} for buying, {+20 … +70} for selling;</li>
 *     <li>main score: the edge over DCA with the same monthly budget ({@link AccumulationScorer}) minus the
 *     median edge of random signals with the same monthly counts — timing alone, see
 *     {@link PeriodResult#overRandomPts()}. Selling is scored on mirrored prices ({@link SignalMirror}), so
 *     there the edge reads as how much more USD the sales got than selling the same BTC evenly;</li>
 *     <li>ranked on the in-sample period only; the out-of-sample period is reported for the in-sample
 *     top {@value #FINALISTS} (non-spike) plus a reference variant;</li>
 *     <li>every period also gets the percentile against {@value #RANDOM_RUNS} random variants, and a variant
 *     whose threshold neighbours score less than half of it is flagged as a spike;</li>
 *     <li>fewer than {@value #MIN_CYCLES} in-sample cycles: not ranked.</li>
 * </ol>
 *
 * <p>Usage: {@code AccumulationGridBacktest [asset|csvPath] [sell]}; default {@code btc} = {@code data/btc_m5.csv}.
 * Writes {@code output/<name>_accumulation_grid[_exit].csv} and Pine markers of the finalists.
 */
@Slf4j
public class AccumulationGridBacktest {

    static final int WARM_UP = 200;
    static final int RANDOM_RUNS = 1000;
    static final long SEED = 20261211L;
    static final int MIN_CYCLES = 20;
    static final int FINALISTS = 5;
    static final List<Timeframe> POOL = List.of(Timeframe.D1, Timeframe.H4, Timeframe.H1, Timeframe.M15, Timeframe.M5);
    static final Settings BUDGET = new Settings(1000, 4, Duration.ofDays(90));
    static final double MIN_DROP_PCT = 1;
    static final int CONTEXT_BARS_AFTER_TROUGH = 3;

    record PeriodDef(String name, YearMonth from, YearMonth toExclusive) {}

    /**
     * The periods everything is scored on; the first one alone ranks. Default: choose on 2023–24, check on
     * 2025–X 2026. Override with {@code -Daccumulation.periods=NAME=YYYY-MM:YYYY-MM,...} (end exclusive),
     * e.g. {@code OKRES=2022-10:2025-11} for one period only — then nothing is checked out of sample.
     */
    static final String DEFAULT_PERIODS = "IS=2023-01:2025-01,OOS=2025-01:2026-11";
    static final List<PeriodDef> PERIODS = parsePeriods(System.getProperty("accumulation.periods", DEFAULT_PERIODS));

    static List<PeriodDef> parsePeriods(String spec) {
        return Arrays.stream(spec.split(",")).map(String::trim).map(p -> {
            String[] nameSpan = p.split("=");
            String[] span = nameSpan[1].split(":");
            return new PeriodDef(nameSpan[0], YearMonth.parse(span[0]), YearMonth.parse(span[1]));
        }).toList();
    }

    /** The period that ranks the variants. */
    static PeriodDef selection() {
        return PERIODS.getFirst();
    }

    /** Appended to output names when the periods are not the default ones, so earlier results stay. */
    static String periodsSuffix() {
        return System.getProperty("accumulation.periods") == null ? ""
                : "_" + PERIODS.getFirst().from() + "_" + PERIODS.getLast().toExclusive().minusMonths(1);
    }

    static String span(PeriodDef p) {
        return p.from() + "–" + p.toExclusive().minusMonths(1);
    }

    /** Thresholds as the simulator sees them: for selling these are mirrored, {-20} meaning wt1 above +20. */
    static double[] thresholds(Side side) {
        return side == Side.BUY ? new double[]{-30, -40, -50, -60, -70} : new double[]{-20, -30, -40, -50, -60, -70};
    }

    record Variant(Side side, Timeframe context, Timeframe window, Timeframe entry, double contextBelow, double windowBelow) {
        String triple() {
            return context + ">" + window + ">" + entry;
        }

        String label() {
            return side == Side.BUY
                    ? String.format(Locale.ROOT, "%s %.0f/%.0f", triple(), contextBelow, windowBelow)
                    : String.format(Locale.ROOT, "%s +%.0f/+%.0f", triple(), -contextBelow, -windowBelow);
        }

        Config config() {
            return new Config(contextBelow, windowBelow, MIN_DROP_PCT, CONTEXT_BARS_AFTER_TROUGH);
        }

        AccumulationPineExporter.Layers layers() {
            return new AccumulationPineExporter.Layers(context.name(), window.name(), entry.name());
        }
    }

    /**
     * {@code overRandomPts} — the edge minus the median edge of random signals with the same monthly counts:
     * the timing skill alone. The raw edge also rewards spending the budget fast (in a rising market
     * money that waits costs), which random signals at the same frequency share and this cancels out.
     */
    record PeriodResult(Score score, int cycles, double randomPercentile, double randomMedian, double[] randomEdges) {
        double overRandomPts() {
            return score.edgePct() - randomMedian;
        }
    }

    static final class Row {
        final Variant variant;
        /** As simulated — on mirrored data for selling; see {@link #real()}. */
        final Result result;
        final Map<String, PeriodResult> periods = new LinkedHashMap<>();
        boolean spike;

        Row(Variant variant, Result result) {
            this.variant = variant;
            this.result = result;
        }

        /** The score on the ranking period. */
        PeriodResult is() {
            return periods.get(selection().name());
        }

        /** Signals at real prices: for selling, the sales. */
        Result real() {
            return variant.side() == Side.SELL ? SignalMirror.result(result) : result;
        }
    }

    /** Candles of every pool timeframe built from one M5 file, with WaveTrend, from a common start. */
    record GridData(String name, List<PriceCandle> m5, Map<Timeframe, List<PriceCandle>> candles,
                    Map<Timeframe, List<Bar>> bars) {
        List<Candle> scorerCandles(Timeframe tf) {
            return candles.get(tf).stream().map(c -> new Candle(c.openTime().toInstant(), c.closeTime().toInstant(),
                    c.high().doubleValue(), c.low().doubleValue(), c.close().doubleValue())).toList();
        }
    }

    public static void main(String[] args) throws Exception {
        GridData data = load(args.length > 0 && !args[0].equalsIgnoreCase("sell") ? args[0] : "btc");
        Side side = Arrays.stream(args).anyMatch(a -> a.equalsIgnoreCase("sell")) ? Side.SELL : Side.BUY;
        String suffix = (side == Side.SELL ? "_exit" : "") + periodsSuffix();

        List<Row> rows = run(data, side);
        Path csv = Paths.get("output/" + data.name() + "_accumulation_grid" + suffix + ".csv");
        Files.createDirectories(csv.getParent());
        writeCsv(csv, rows);
        List<Row> finalists = report(data.name(), rows, side);
        exportFinalists(data.name(), finalists, side);
        writeDetails(Paths.get("output/" + data.name() + "_accumulation_grid" + suffix + "_details.json"), finalists,
                reference(rows, side), data.candles().get(Timeframe.D1));
    }

    static GridData load(String arg) throws java.io.IOException {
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
        return new GridData(name, m5, candles, bars);
    }

    /** Simulates and scores every variant of {@code side}, then flags the in-sample spikes. */
    static List<Row> run(GridData data, Side side) {
        boolean sell = side == Side.SELL;
        Map<Timeframe, List<Bar>> bars = new EnumMap<>(Timeframe.class);
        data.bars().forEach((tf, list) -> bars.put(tf, sell ? SignalMirror.bars(list) : list));
        List<Candle> d1 = data.scorerCandles(Timeframe.D1);
        List<Candle> h1 = data.scorerCandles(Timeframe.H1);
        AccumulationScorer scorer = new AccumulationScorer(BUDGET, sell ? SignalMirror.candles(d1) : d1,
                sell ? SignalMirror.candles(h1) : h1);
        double[] closes = data.m5().stream().mapToDouble(c -> c.close().doubleValue()).toArray();
        RandomBaseline random = new RandomBaseline(
                data.m5().stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                sell ? SignalMirror.prices(closes) : closes);

        List<Row> rows = new ArrayList<>();
        long started = System.currentTimeMillis();
        for (Variant v : variants(side)) {
            Result r = new MomentumAccumulationSimulator(v.config())
                    .run(bars.get(v.entry()), bars.get(v.window()), bars.get(v.context()));
            Row row = new Row(v, r);
            List<Signal> signals = r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
            for (PeriodDef p : PERIODS) {
                Score score = scorer.score(signals, p.from(), p.toExclusive());
                double[] edges = random.edges(scorer, signals, p.from(), p.toExclusive(), RANDOM_RUNS, SEED);
                row.periods.put(p.name(), new PeriodResult(score, cyclesIn(r, p),
                        RandomBaseline.percentile(score.edgePct(), edges), RandomBaseline.median(edges), edges));
            }
            rows.add(row);
        }
        flagSpikes(rows);
        log.info("Grid of {} {} variants scored in {} s", rows.size(), side, (System.currentTimeMillis() - started) / 1000);
        return rows;
    }

    /** Eligible variants (enough in-sample cycles), best in-sample score over random first. */
    static List<Row> ranked(List<Row> rows) {
        return rows.stream()
                .filter(r -> r.is().cycles() >= MIN_CYCLES && !Double.isNaN(r.is().overRandomPts()))
                .sorted(Comparator.comparingDouble((Row r) -> r.is().overRandomPts()).reversed())
                .toList();
    }

    static List<Row> finalists(List<Row> rows) {
        return ranked(rows).stream().filter(r -> !r.spike).limit(FINALISTS).collect(Collectors.toCollection(ArrayList::new));
    }

    /** Buying: the original H4/H1/M5 -50/-60. Selling: the mirror image of the buying winner, H4/M15/M5 +60/+50. */
    static Row reference(List<Row> rows, Side side) {
        Timeframe window = side == Side.BUY ? Timeframe.H1 : Timeframe.M15;
        double c = side == Side.BUY ? -50 : -60;
        double w = side == Side.BUY ? -60 : -50;
        return rows.stream().filter(r -> r.variant.context() == Timeframe.H4 && r.variant.window() == window
                && r.variant.entry() == Timeframe.M5 && r.variant.contextBelow() == c && r.variant.windowBelow() == w)
                .findFirst().orElseThrow();
    }

    static List<Variant> variants(Side side) {
        List<Variant> out = new ArrayList<>();
        double[] th = thresholds(side);
        for (int c = 0; c < POOL.size(); c++) {
            for (int w = c + 1; w < POOL.size(); w++) {
                for (int e = w + 1; e < POOL.size(); e++) {
                    for (double cb : th) {
                        for (double wb : th) {
                            out.add(new Variant(side, POOL.get(c), POOL.get(w), POOL.get(e), cb, wb));
                        }
                    }
                }
            }
        }
        return out;
    }

    private static int cyclesIn(Result r, PeriodDef p) {
        Instant a = p.from().atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = p.toExclusive().atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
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
                Row nb = byKey.get(key(new Variant(v.side(), v.context(), v.window(), v.entry(),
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

    private static List<Row> report(String name, List<Row> rows, Side side) {
        List<Row> ranked = ranked(rows);
        Row reference = reference(rows, side);
        List<Row> finalists = finalists(rows);
        boolean sell = side == Side.SELL;

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ SIATKA %s · %s · %d wariantów · %s ══%n",
                sell ? "SPRZEDAŻY (szczyty)" : "AKUMULACJI", name.toUpperCase(Locale.ROOT), rows.size(),
                PERIODS.stream().map(p -> p.name() + " " + span(p)).collect(Collectors.joining(", "))));
        s.append(String.format(Locale.ROOT, "%s; ranking tylko na " + selection().name()
                        + ", po przewadze nad losowymi; min. %d cykli (spełnia %d)%n",
                sell ? "co miesiąc ta sama ilość BTC do sprzedania, pakiet 1/4, niesprzedane po 90 dniach idzie po rynku; przewaga = ile więcej USD niż sprzedaż równomierna"
                        : String.format(Locale.ROOT, "budżet %.0f USD/mies., pakiet 1/%d, zamiatanie po %d dniach",
                        BUDGET.monthlyBudget(), BUDGET.packetsPerMonth(), BUDGET.sweepAfter().toDays()),
                MIN_CYCLES, ranked.size()));
        s.append(String.format(Locale.ROOT, "kontrola: %s %s ma %d sygnałów w całych danych; losowe: mediana przewagi %s%n",
                sell ? "lustro zakupów" : "obecny wariant", reference.variant.label(), reference.result.buys().size(),
                reference.periods.entrySet().stream().map(e -> String.format(Locale.ROOT, "%s %+.2f%%", e.getKey(),
                        e.getValue().randomMedian())).collect(Collectors.joining(", "))));

        s.append("\nTOP 10 NA " + selection().name() + "\n");
        header(s, false);
        ranked.stream().limit(10).forEach(r -> line(s, r, r.is(), "", false));

        s.append(String.format(Locale.ROOT, "%nFINALIŚCI (top %d bez szpilek + %s), wszystkie okresy%n", FINALISTS,
                sell ? "lustro zakupów" : "obecny"));
        header(s, true);
        List<Row> shown = new ArrayList<>(finalists);
        if (!shown.contains(reference)) {
            shown.add(reference);
        }
        for (Row r : shown) {
            for (PeriodDef p : PERIODS) {
                line(s, r, r.periods.get(p.name()), p.name(), true);
            }
        }
        log.info(s.toString());
        return finalists;
    }

    private static void header(StringBuilder s, boolean withPeriod) {
        s.append(String.format(Locale.ROOT, "%-22s %-6s %6s %6s %8s %7s %6s %6s %6s %7s %7s %7s  %s%n",
                "wariant", withPeriod ? "okr." : "", "cykle", "sygn.", "nad los.", "przew.", "zamiat", "los.%", "poz30",
                "nadw7", "nadw30", "nadw90", "przewaga rok po roku"));
    }

    private static void line(StringBuilder s, Row r, PeriodResult p, String period, boolean withPeriod) {
        Score sc = p.score();
        String years = sc.edgePctByYear().entrySet().stream()
                .map(e -> String.format(Locale.ROOT, "%d %+.1f", e.getKey(), e.getValue()))
                .collect(Collectors.joining("  "));
        s.append(String.format(Locale.ROOT, "%-22s %-6s %6d %6d %+7.2fpp %+6.2f%% %5.0f%% %6.0f %5.0f%% %+6.1f%% %+6.1f%% %+6.1f%%  %s%s%n",
                r.variant.label(), withPeriod ? period : "", p.cycles(), sc.signals(),
                p.overRandomPts(), sc.edgePct(), sc.sweptPct(), p.randomPercentile(), sc.position30Pct(),
                sc.excess7Pct(), sc.excess30Pct(), sc.excess90Pct(), years, r.spike ? "  [szpilka]" : ""));
    }

    private static void writeCsv(Path out, List<Row> rows) throws java.io.IOException {
        List<String> lines = new ArrayList<>();
        lines.add("context,window,entry,context_below,window_below,period,cycles,signals,missed,edge_pct,avg_price,"
                + "dca_avg_price,swept_pct,random_percentile,random_median_pct,over_random_pts,position7_pct,position30_pct,"
                + "drawdown30_pct,excess7_pct,excess30_pct,excess90_pct,spike_is,edge_by_year");
        for (Row r : rows) {
            boolean sell = r.variant.side() == Side.SELL;
            for (Map.Entry<String, PeriodResult> e : r.periods.entrySet()) {
                Score sc = e.getValue().score();
                String years = sc.edgePctByYear().entrySet().stream()
                        .map(y -> String.format(Locale.ROOT, "%d:%.2f", y.getKey(), y.getValue()))
                        .collect(Collectors.joining(" "));
                // Selling: thresholds with their real sign, average prices back in USD.
                double sign = sell ? -1 : 1;
                double avg = sell ? 1 / sc.avgPrice() : sc.avgPrice();
                double dca = sell ? 1 / sc.dcaAvgPrice() : sc.dcaAvgPrice();
                lines.add(String.format(Locale.ROOT,
                        "%s,%s,%s,%.0f,%.0f,%s,%d,%d,%d,%.3f,%.2f,%.2f,%.1f,%.1f,%.3f,%.3f,%.1f,%.1f,%.2f,%.2f,%.2f,%.2f,%s,%s",
                        r.variant.context(), r.variant.window(), r.variant.entry(), sign * r.variant.contextBelow(),
                        sign * r.variant.windowBelow(), e.getKey(), e.getValue().cycles(), sc.signals(), sc.missedSignals(),
                        sc.edgePct(), avg, dca, sc.sweptPct(), e.getValue().randomPercentile(),
                        e.getValue().randomMedian(), e.getValue().overRandomPts(), sc.position7Pct(), sc.position30Pct(), sc.drawdown30Pct(),
                        sc.excess7Pct(), sc.excess30Pct(), sc.excess90Pct(), r.spike, years));
            }
        }
        Files.write(out, lines);
        log.info("Grid written to {}", out);
    }

    private static void exportFinalists(String name, List<Row> finalists, Side side) throws java.io.IOException {
        AccumulationPineExporter exporter = new AccumulationPineExporter();
        String kind = side == Side.SELL ? "exit" : "grid";
        for (int i = 0; i < finalists.size(); i++) {
            Row r = finalists.get(i);
            Variant v = r.variant;
            String slug = String.format(Locale.ROOT, "%s_%s_%s_%.0f_%.0f", v.context(), v.window(), v.entry(),
                    Math.abs(v.contextBelow()), Math.abs(v.windowBelow())).toLowerCase(Locale.ROOT);
            exporter.export(List.of(new Track(side, r.real().cycles(), v.config(), v.layers())),
                    String.format(Locale.ROOT, "%s %s #%d %s", name.toUpperCase(Locale.ROOT),
                            side == Side.SELL ? "sprzedaż" : "siatka", i + 1, v.label()),
                    statsRows(r), Paths.get("output/" + name + "_" + kind + periodsSuffix() + "_top" + (i + 1) + "_" + slug + ".pine"));
        }
    }

    /** Scores of the run for the Pine table; no apostrophes, the values go into single-quoted Pine strings. */
    static List<String[]> statsRows(Row r) {
        boolean sell = r.variant.side() == Side.SELL;
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"Reguły", AccumulationPineExporter.rules(new Track(r.variant.side(), List.of(),
                r.variant.config(), r.variant.layers()))});
        for (PeriodDef p : PERIODS) {
            PeriodResult pr = r.periods.get(p.name());
            out.add(new String[]{p.name() + " " + span(p), String.format(Locale.ROOT, "%d cykli, %d %s",
                    pr.cycles(), pr.score().signals(), sell ? "sprzedaży" : "zakupów")});
            out.add(new String[]{sell ? "  przewaga nad sprzedażą równą" : "  przewaga nad DCA",
                    String.format(Locale.ROOT, "%+.2f%% (losowe %+.2f%%)", pr.score().edgePct(), pr.randomMedian())});
            out.add(new String[]{"  nad losowymi", String.format(Locale.ROOT, "%+.2f pp, lepszy od %.0f%% losowych",
                    pr.overRandomPts(), pr.randomPercentile())});
        }
        return out;
    }

    /** Everything the HTML report draws that the CSV does not hold, from this very run. Prices are real. */
    private static void writeDetails(Path out, List<Row> finalists, Row reference, List<PriceCandle> d1) throws java.io.IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("periods", PERIODS.stream().map(p -> Map.of("name", p.name(), "from", p.from().toString(),
                "toExclusive", p.toExclusive().toString())).toList());
        root.put("budget", Map.of("monthlyUsd", BUDGET.monthlyBudget(), "packetsPerMonth", BUDGET.packetsPerMonth(),
                "sweepDays", BUDGET.sweepAfter().toDays(), "randomRuns", RANDOM_RUNS, "seed", SEED));
        root.put("d1", d1.stream().map(c -> List.of(c.openTime().toInstant().toEpochMilli(), c.close().doubleValue())).toList());
        List<Map<String, Object>> variants = new ArrayList<>();
        List<Row> all = new ArrayList<>(finalists);
        if (!all.contains(reference)) {
            all.add(reference);
        }
        for (Row r : all) {
            Map<String, Object> v = new LinkedHashMap<>();
            boolean sell = r.variant.side() == Side.SELL;
            v.put("label", r.variant.label());
            v.put("side", r.variant.side().name());
            v.put("role", r == reference ? "current" : "finalist" + (finalists.indexOf(r) + 1));
            v.put("context", r.variant.context().name());
            v.put("window", r.variant.window().name());
            v.put("entry", r.variant.entry().name());
            v.put("contextBelow", sell ? -r.variant.contextBelow() : r.variant.contextBelow());
            v.put("windowBelow", sell ? -r.variant.windowBelow() : r.variant.windowBelow());
            Map<String, Object> periods = new LinkedHashMap<>();
            r.periods.forEach((name, pr) -> periods.put(name, Map.of(
                    "edgePct", pr.score().edgePct(), "randomMedianPct", pr.randomMedian(),
                    "overRandomPts", pr.overRandomPts(), "randomPercentile", pr.randomPercentile(),
                    "signals", pr.score().signals(), "cycles", pr.cycles(), "sweptPct", pr.score().sweptPct(),
                    "randomEdges", pr.randomEdges())));
            v.put("periods", periods);
            Result real = r.real();
            v.put("cycles", real.cycles().stream().map(c -> Arrays.asList(
                    c.start().toInstant().toEpochMilli(),
                    c.end() == null ? null : c.end().toInstant().toEpochMilli(), c.buys().size())).toList());
            v.put("buys", real.buys().stream().map(b -> List.of(
                    b.time().toInstant().toEpochMilli(), b.price(), b.cycle(), b.number())).toList());
            variants.add(v);
        }
        root.put("variants", variants);
        new com.fasterxml.jackson.databind.ObjectMapper().writeValue(out.toFile(), root);
        log.info("Report details written to {}", out);
    }

    /** WaveTrend over the whole series, then only the candles closing at or after {@code from}. */
    static List<Bar> bars(List<PriceCandle> candles, ZonedDateTime from) {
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
}
