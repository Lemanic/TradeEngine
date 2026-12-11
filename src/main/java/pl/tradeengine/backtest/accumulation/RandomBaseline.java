package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * „Would buying at random have done as well?” — the same number of buys in every month as the strategy,
 * but at random moments (uniform over the month's candles, at their close), scored by the same
 * {@link AccumulationScorer}. The share of random runs the strategy beats is its percentile: a strategy
 * at the 50th is no better than chance. A fixed seed makes every run repeatable.
 */
public final class RandomBaseline {

    private final long[] closeMs;
    private final double[] close;

    /** The candles random buys are drawn from (in practice M5), sorted by close time. */
    public RandomBaseline(long[] closeMs, double[] close) {
        if (closeMs.length != close.length) {
            throw new IllegalArgumentException("closeMs and close must have the same length");
        }
        this.closeMs = closeMs;
        this.close = close;
    }

    /** Edges of {@code runs} random variants with the monthly buy counts of {@code signals} in {@code [from, to)}. */
    public double[] edges(AccumulationScorer scorer, List<Signal> signals, YearMonth from, YearMonth toExclusive,
                          int runs, long seed) {
        Map<YearMonth, Integer> perMonth = new LinkedHashMap<>();
        for (YearMonth m = from; m.isBefore(toExclusive); m = m.plusMonths(1)) {
            perMonth.put(m, 0);
        }
        for (Signal s : signals) {
            YearMonth m = YearMonth.from(s.time().atZone(ZoneOffset.UTC));
            perMonth.computeIfPresent(m, (k, v) -> v + 1);
        }

        SplittableRandom random = new SplittableRandom(seed);
        double[] edges = new double[runs];
        for (int run = 0; run < runs; run++) {
            edges[run] = scorer.edgePct(draw(perMonth, random), from, toExclusive);
        }
        return edges;
    }

    /** {@code count} random buys in each month, at candle closes inside it. */
    List<Signal> draw(Map<YearMonth, Integer> perMonth, SplittableRandom random) {
        List<Signal> drawn = new ArrayList<>();
        for (Map.Entry<YearMonth, Integer> e : perMonth.entrySet()) {
            int a = firstClosingAtOrAfter(start(e.getKey()));
            int b = firstClosingAtOrAfter(start(e.getKey().plusMonths(1)));
            if (b <= a) {
                continue;
            }
            for (int k = 0; k < e.getValue(); k++) {
                int i = a + random.nextInt(b - a);
                drawn.add(new Signal(Instant.ofEpochMilli(closeMs[i]), close[i]));
            }
        }
        return drawn;
    }

    /** Share of {@code edges} strictly below {@code edge}, ties counted half, in percent. */
    public static double percentile(double edge, double[] edges) {
        if (edges.length == 0 || Double.isNaN(edge)) {
            return Double.NaN;
        }
        double below = 0;
        for (double e : edges) {
            if (e < edge) {
                below++;
            } else if (e == edge) {
                below += 0.5;
            }
        }
        return below / edges.length * 100;
    }

    public static double median(double[] edges) {
        double[] sorted = edges.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        return n == 0 ? Double.NaN : n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
    }

    private static long start(YearMonth m) {
        return m.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    }

    private int firstClosingAtOrAfter(long time) {
        int i = Arrays.binarySearch(closeMs, time);
        if (i < 0) {
            return -i - 1;
        }
        while (i > 0 && closeMs[i - 1] == time) {
            i--;
        }
        return i;
    }
}
