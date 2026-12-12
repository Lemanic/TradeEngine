package pl.tradeengine.backtest;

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
import pl.tradeengine.backtest.accumulation.RandomBaseline;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Parameters re-chosen as time goes, never with data from the future ({@code docs/momentum-accumulation-research.md}
 * 3.17). The buy variants of the timeframe grid (81 triples × 9 threshold pairs) are simulated once; then, before
 * every month (like mastermind: the previous month, also 3 and 6) or every day (a rolling window of 14 … 180 days),
 * the variant that bought cheapest in the window — mean (average daily close of the window / buy price) − 1, at
 * least 2 buys — is chosen and only its buys of the next month / day are kept. Choice A: the best single variant;
 * choice B: the best triple by the mean over its threshold pairs, traded with the middle pair (−60/−50). The glued
 * signals are scored like any fixed variant: edge over DCA minus the median of 1000 random signal sets.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationWalkForwardBacktest [-Dexec.args=binance]</pre>
 */
public class AccumulationWalkForwardBacktest {

    static final int MIN_BUYS = 2;
    static final int MIDDLE = 4;   // index of −60/−50 among the 9 pairs (context −50/−60/−70 × window −40/−50/−60)

    record Variant(String triple, double contextBelow, double windowBelow, long[] t, double[] price, double[] invPrefix) {
        String label() {
            return String.format(Locale.ROOT, "%s %.0f/%.0f", triple, contextBelow, windowBelow);
        }

        int from(long ms) {
            int i = Arrays.binarySearch(t, ms);
            return i >= 0 ? firstAt(i) : -i - 1;
        }

        private int firstAt(int i) {
            while (i > 0 && t[i - 1] == t[i]) {
                i--;
            }
            return i;
        }
    }

    record Days(long[] closeMs, double[] closePrefix) {
        /** Mean daily close of the days closing in (from, to]; NaN without one. */
        double meanClose(long from, long to) {
            int a = upper(from);
            int b = upper(to);
            return b > a ? (closePrefix[b] - closePrefix[a]) / (b - a) : Double.NaN;
        }

        private int upper(long ms) {
            int i = Arrays.binarySearch(closeMs, ms);
            if (i >= 0) {
                while (i + 1 < closeMs.length && closeMs[i + 1] == ms) {
                    i++;
                }
                return i + 1;
            }
            return -i - 1;
        }
    }

    public static void main(String[] args) throws Exception {
        boolean binance = Arrays.asList(args).contains("binance");
        List<PeriodDef> periods = binance
                ? List.of(new PeriodDef("2018-19", YearMonth.of(2018, 1), YearMonth.of(2020, 1)),
                new PeriodDef("2020-21", YearMonth.of(2020, 1), YearMonth.of(2022, 1)),
                new PeriodDef("2022-01..06", YearMonth.of(2022, 1), YearMonth.of(2022, 7)))
                : List.of(new PeriodDef("hossa", YearMonth.of(2022, 7), YearMonth.of(2025, 11)),
                new PeriodDef("2022-07..2023", YearMonth.of(2022, 7), YearMonth.of(2024, 1)),
                new PeriodDef("2024..2025-10", YearMonth.of(2024, 1), YearMonth.of(2025, 11)));
        if (binance) {
            AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2017, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        }
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(
                Path.of(binance ? "data/binance/btcusdt_m5.csv" : "data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> bars = new LinkedHashMap<>();
        AccumulationTimeframeGridBacktest.TF.forEach((n, d) -> bars.put(n, AccumulationTimeframeGridBacktest.bars(m5, d)));

        // every variant once
        List<Variant> variants = new ArrayList<>();
        Map<String, List<Integer>> byTriple = new LinkedHashMap<>();
        for (String e : AccumulationTimeframeGridBacktest.ENTRY) {
            for (String w : AccumulationTimeframeGridBacktest.WINDOW) {
                for (String c : AccumulationTimeframeGridBacktest.CONTEXT) {
                    var tf = AccumulationTimeframeGridBacktest.TF;
                    if (tf.get(e).compareTo(tf.get(w)) >= 0 || tf.get(w).compareTo(tf.get(c)) >= 0) {
                        continue;
                    }
                    String triple = c + ">" + w + ">" + e;
                    for (double cb : AccumulationTimeframeGridBacktest.CONTEXT_BELOW) {
                        for (double wb : AccumulationTimeframeGridBacktest.WINDOW_BELOW) {
                            var r = new MomentumAccumulationSimulator(new Config(cb, wb, 1, 3)).run(bars.get(e), bars.get(w), bars.get(c));
                            long[] t = r.buys().stream().mapToLong(b -> b.time().toInstant().toEpochMilli()).toArray();
                            double[] p = r.buys().stream().mapToDouble(MomentumAccumulationSimulator.Buy::price).toArray();
                            double[] inv = new double[p.length + 1];
                            for (int i = 0; i < p.length; i++) {
                                inv[i + 1] = inv[i] + 1 / p[i];
                            }
                            byTriple.computeIfAbsent(triple, k -> new ArrayList<>()).add(variants.size());
                            variants.add(new Variant(triple, cb, wb, t, p, inv));
                        }
                    }
                }
            }
        }
        List<PriceCandle> d1c = CandleResampler.resample(m5, Timeframe.D1);
        long[] dClose = d1c.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray();
        double[] dPrefix = new double[dClose.length + 1];
        for (int i = 0; i < dClose.length; i++) {
            dPrefix[i + 1] = dPrefix[i] + d1c.get(i).close().doubleValue();
        }
        Days days = new Days(dClose, dPrefix);

        AccumulationScorer scorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)), scorer(d1c),
                scorer(CandleResampler.resample(m5, Timeframe.H1)));
        RandomBaseline random = new RandomBaseline(m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray());

        int fallback = indexOf(variants, "H4>M15>M5", -60, -50);
        LocalDate start = periods.getFirst().from().atDay(1);
        LocalDate end = periods.getLast().toExclusive().atDay(1);

        Map<String, Choice> strategies = new LinkedHashMap<>();
        strategies.put("stały H8>M10>M5 -50/-50", fixed(variants, indexOf(variants, "H8>M10>M5", -50, -50)));
        strategies.put("stały H4>M15>M5 -60/-50 (obecny)", fixed(variants, fallback));
        for (int months : new int[]{1, 3, 6}) {
            for (boolean triple : new boolean[]{false, true}) {
                strategies.put(String.format("co miesiąc, %d mies. wstecz, %s", months, triple ? "B trójka" : "A wariant"),
                        monthly(variants, byTriple, days, start, end, months, triple, fallback));
            }
        }
        for (int n : new int[]{14, 30, 60, 90, 180}) {
            for (boolean triple : new boolean[]{false, true}) {
                strategies.put(String.format("co dzień, %d dni wstecz, %s", n, triple ? "B trójka" : "A wariant"),
                        rolling(variants, byTriple, days, start, end, n, triple, fallback));
            }
        }

        System.out.printf("%-38s | %s | zakupy/mies | zmian wyboru/mies | najczęściej wybierane%n", "strategia",
                String.join(" | ", periods.stream().map(p -> String.format("%-13s", p.name())).toList()));
        double months = periods.getFirst().from().until(periods.getFirst().toExclusive(), java.time.temporal.ChronoUnit.MONTHS);
        for (var en : strategies.entrySet()) {
            Choice ch = en.getValue();
            StringBuilder line = new StringBuilder(String.format("%-38s |", en.getKey()));
            int buys = 0;
            for (int i = 0; i < periods.size(); i++) {
                PeriodDef p = periods.get(i);
                Score s = scorer.score(ch.signals(), p.from(), p.toExclusive());
                double[] edges = random.edges(scorer, ch.signals(), p.from(), p.toExclusive(), 1000, 20261212L);
                line.append(String.format(Locale.ROOT, " %+6.2f pp    |", s.edgePct() - RandomBaseline.median(edges)));
                if (i == 0) {
                    buys = s.signals();
                }
            }
            line.append(String.format(Locale.ROOT, "    %4.1f     |      %5.1f        | %s", buys / months,
                    ch.switches() / (double) Math.max(1, ch.steps()) * ch.stepsPerMonth(), ch.top()));
            System.out.println(line);
        }
    }

    /** What a strategy bought, how often its choice changed and what it chose most. */
    record Choice(List<Signal> signals, int switches, int steps, double stepsPerMonth, String top) {}

    static Choice fixed(List<Variant> variants, int v) {
        Variant x = variants.get(v);
        List<Signal> s = new ArrayList<>();
        for (int i = 0; i < x.t().length; i++) {
            s.add(new Signal(Instant.ofEpochMilli(x.t()[i]), x.price()[i]));
        }
        return new Choice(s, 0, 1, 1, x.label());
    }

    static Choice monthly(List<Variant> variants, Map<String, List<Integer>> byTriple, Days days, LocalDate start,
                          LocalDate end, int monthsBack, boolean triple, int fallback) {
        List<long[]> steps = new ArrayList<>();
        for (LocalDate m = start; m.isBefore(end); m = m.plusMonths(1)) {
            steps.add(new long[]{ms(m.minusMonths(monthsBack)), ms(m), ms(m.plusMonths(1))});
        }
        return walk(variants, byTriple, days, steps, triple, fallback, 1);
    }

    static Choice rolling(List<Variant> variants, Map<String, List<Integer>> byTriple, Days days, LocalDate start,
                          LocalDate end, int daysBack, boolean triple, int fallback) {
        List<long[]> steps = new ArrayList<>();
        for (LocalDate d = start; d.isBefore(end); d = d.plusDays(1)) {
            steps.add(new long[]{ms(d.minusDays(daysBack)), ms(d), ms(d.plusDays(1))});
        }
        return walk(variants, byTriple, days, steps, triple, fallback, 30.4);
    }

    /** Each step: {window from, window to = trading from, trading to}. */
    static Choice walk(List<Variant> variants, Map<String, List<Integer>> byTriple, Days days, List<long[]> steps,
                       boolean triple, int fallback, double stepsPerMonth) {
        List<Signal> out = new ArrayList<>();
        Map<String, Integer> chosen = new HashMap<>();
        int current = fallback;
        int switches = 0;
        for (long[] st : steps) {
            double mean = days.meanClose(st[0], st[1]);
            int pick = -1;
            if (!Double.isNaN(mean)) {
                pick = triple ? bestTriple(variants, byTriple, st, mean) : bestVariant(variants, st, mean);
            }
            if (pick >= 0 && pick != current) {
                switches++;
                current = pick;
            }
            chosen.merge(triple ? variants.get(current).triple() : variants.get(current).label(), 1, Integer::sum);
            Variant v = variants.get(current);
            for (int i = v.from(st[1]); i < v.t().length && v.t()[i] < st[2]; i++) {
                out.add(new Signal(Instant.ofEpochMilli(v.t()[i]), v.price()[i]));
            }
        }
        int total = steps.size();
        String top = chosen.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(3)
                .map(e -> String.format(Locale.ROOT, "%s %.0f%%", e.getKey(), 100.0 * e.getValue() / total))
                .collect(Collectors.joining(", "));
        return new Choice(out, switches, total, stepsPerMonth, chosen.size() + " różnych; " + top);
    }

    /** mean(avg close / price) − 1 over the buys in [from, to); NaN below MIN_BUYS. */
    static double quality(Variant v, long from, long to, double meanClose) {
        int a = v.from(from);
        int b = v.from(to);
        int n = b - a;
        return n < MIN_BUYS ? Double.NaN : meanClose * (v.invPrefix()[b] - v.invPrefix()[a]) / n - 1;
    }

    static int bestVariant(List<Variant> variants, long[] st, double mean) {
        int best = -1;
        double bestQ = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < variants.size(); i++) {
            double q = quality(variants.get(i), st[0], st[1], mean);
            if (!Double.isNaN(q) && q > bestQ) {
                bestQ = q;
                best = i;
            }
        }
        return best;
    }

    static int bestTriple(List<Variant> variants, Map<String, List<Integer>> byTriple, long[] st, double mean) {
        int best = -1;
        double bestQ = Double.NEGATIVE_INFINITY;
        for (List<Integer> idx : byTriple.values()) {
            double sum = 0;
            int n = 0;
            for (int i : idx) {
                double q = quality(variants.get(i), st[0], st[1], mean);
                if (!Double.isNaN(q)) {
                    sum += q;
                    n++;
                }
            }
            if (n >= 5 && sum / n > bestQ) {
                bestQ = sum / n;
                best = idx.get(MIDDLE);
            }
        }
        return best;
    }

    static int indexOf(List<Variant> variants, String triple, double cb, double wb) {
        for (int i = 0; i < variants.size(); i++) {
            Variant v = variants.get(i);
            if (v.triple().equals(triple) && v.contextBelow() == cb && v.windowBelow() == wb) {
                return i;
            }
        }
        throw new IllegalArgumentException(triple);
    }

    private static long ms(LocalDate d) {
        return d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    }

    private static List<Candle> scorer(List<PriceCandle> list) {
        return list.stream().map(k -> new Candle(k.openTime().toInstant(), k.closeTime().toInstant(),
                k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }
}
