package pl.tradeengine.backtest.scouts;

import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Do losses come in runs? Step 1 of {@code docs/zwiadowcy-sekwencyjnosc.md}: the scouts can only help when a loss
 * makes the next loss more likely. Pure, no Spring.
 *
 * <p>Outcomes are taken in start order, and each is paired with its <b>known</b> predecessor: the one that ended
 * last before it started — the only one a scout rule could have reacted to. (With overlapping positions the
 * previous one by start is often still open, and pairing with it would find runs no rule can use.)
 *
 * <p>Measures: P(loss | known loss) against P(loss | known win), with a one-sided permutation p-value of their
 * difference (outcomes shuffled, the pairing kept); the Wald–Wolfowitz runs test on the sequence in start order (a
 * negative z = fewer runs = losses together); the mean length of loss streaks with its permutation p-value.
 */
public final class LossClustering {

    public record Outcome(long startMs, long endMs, boolean loss) {}

    public record Result(int n, int losses, double pLoss, double pLossAfterLoss, double pLossAfterWin,
                         int afterLoss, int afterWin, double diffP, double runsZ, double meanLossStreak,
                         double streakP) {

        public double diff() {
            return pLossAfterLoss - pLossAfterWin;
        }
    }

    private LossClustering() {
    }

    public static List<Outcome> trades(List<Trade> trades) {
        return trades.stream().map(t -> new Outcome(t.entryMs(), t.exitMs(), t.loss())).toList();
    }

    /** One outcome per buy cycle: from its first entry to its last exit, a loss when the sum (in % of equity) is. */
    public static List<Outcome> cycles(List<Trade> trades) {
        Map<Integer, List<Trade>> byCycle = new LinkedHashMap<>();
        for (Trade t : trades) {
            byCycle.computeIfAbsent(t.cycle(), k -> new ArrayList<>()).add(t);
        }
        List<Outcome> out = new ArrayList<>();
        for (List<Trade> c : byCycle.values()) {
            long start = c.stream().mapToLong(Trade::entryMs).min().orElseThrow();
            long end = c.stream().mapToLong(Trade::exitMs).max().orElseThrow();
            double sum = c.stream().mapToDouble(Trade::netPct).sum();
            out.add(new Outcome(start, end, sum < 0));
        }
        return out;
    }

    public static Result of(List<Outcome> outcomes, int permutations, long seed) {
        List<Outcome> o = outcomes.stream().sorted(Comparator.comparingLong(Outcome::startMs)).toList();
        int n = o.size();
        boolean[] loss = new boolean[n];
        for (int i = 0; i < n; i++) {
            loss[i] = o.get(i).loss();
        }
        int[] prev = knownPredecessors(o);
        double[] cond = conditional(loss, prev);
        double streak = meanLossStreak(loss);

        SplittableRandom rnd = new SplittableRandom(seed);
        boolean[] shuffled = loss.clone();
        int diffHits = 0;
        int streakHits = 0;
        double observedDiff = cond[0] - cond[1];
        for (int k = 0; k < permutations; k++) {
            for (int i = n - 1; i > 0; i--) {
                int j = rnd.nextInt(i + 1);
                boolean t = shuffled[i];
                shuffled[i] = shuffled[j];
                shuffled[j] = t;
            }
            double[] c = conditional(shuffled, prev);
            if (c[0] - c[1] >= observedDiff) {
                diffHits++;
            }
            if (meanLossStreak(shuffled) >= streak) {
                streakHits++;
            }
        }
        int losses = 0;
        for (boolean b : loss) {
            losses += b ? 1 : 0;
        }
        return new Result(n, losses, n == 0 ? Double.NaN : (double) losses / n, cond[0], cond[1], (int) cond[2],
                (int) cond[3], (diffHits + 1.0) / (permutations + 1), runsZ(loss), streak,
                (streakHits + 1.0) / (permutations + 1));
    }

    /** For each outcome (sorted by start) the index of the one that ended last at or before its start, or −1. */
    static int[] knownPredecessors(List<Outcome> sortedByStart) {
        int n = sortedByStart.size();
        Integer[] byEnd = new Integer[n];
        for (int i = 0; i < n; i++) {
            byEnd[i] = i;
        }
        Arrays.sort(byEnd, Comparator.comparingLong(i -> sortedByStart.get(i).endMs()));
        int[] prev = new int[n];
        int p = 0;
        int last = -1;
        for (int i = 0; i < n; i++) {
            long start = sortedByStart.get(i).startMs();
            while (p < n && sortedByStart.get(byEnd[p]).endMs() <= start) {
                last = byEnd[p++];
            }
            prev[i] = last;
        }
        return prev;
    }

    /** {P(loss | known loss), P(loss | known win), count after a loss, count after a win}. */
    static double[] conditional(boolean[] loss, int[] prev) {
        int ll = 0;
        int l = 0;
        int wl = 0;
        int w = 0;
        for (int i = 0; i < loss.length; i++) {
            if (prev[i] < 0) {
                continue;
            }
            if (loss[prev[i]]) {
                l++;
                ll += loss[i] ? 1 : 0;
            } else {
                w++;
                wl += loss[i] ? 1 : 0;
            }
        }
        return new double[]{l == 0 ? Double.NaN : (double) ll / l, w == 0 ? Double.NaN : (double) wl / w, l, w};
    }

    static double meanLossStreak(boolean[] loss) {
        int streaks = 0;
        int total = 0;
        int run = 0;
        for (boolean b : loss) {
            if (b) {
                run++;
            } else if (run > 0) {
                streaks++;
                total += run;
                run = 0;
            }
        }
        if (run > 0) {
            streaks++;
            total += run;
        }
        return streaks == 0 ? 0 : (double) total / streaks;
    }

    /** Wald–Wolfowitz: (runs − expected) / sd; negative when outcomes of a kind stick together. */
    static double runsZ(boolean[] x) {
        int n1 = 0;
        for (boolean b : x) {
            n1 += b ? 1 : 0;
        }
        int n2 = x.length - n1;
        int n = x.length;
        if (n1 == 0 || n2 == 0 || n < 3) {
            return Double.NaN;
        }
        int runs = 1;
        for (int i = 1; i < n; i++) {
            if (x[i] != x[i - 1]) {
                runs++;
            }
        }
        double e = 2.0 * n1 * n2 / n + 1;
        double v = 2.0 * n1 * n2 * (2.0 * n1 * n2 - n) / ((double) n * n * (n - 1));
        return (runs - e) / Math.sqrt(v);
    }
}
