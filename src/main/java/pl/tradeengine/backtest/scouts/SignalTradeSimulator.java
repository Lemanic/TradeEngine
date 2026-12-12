package pl.tradeengine.backtest.scouts;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Buy alerts as long trades ({@code docs/zwiadowcy-sekwencyjnosc.md}): each entry has a stop loss in %, and leaves
 * either at a take profit in % or at the next sell alert. Pure, no Spring.
 *
 * <p>Two position models: {@link Model#ONE_AT_A_TIME} holds at most one position (mastermind's way — alerts while it
 * is open are skipped) at {@code size} of equity; {@link Model#EACH_ALERT} opens one per alert at {@code size} each,
 * at most {@code maxOpen} at once (so ¼ and 4 keep the whole at x1).
 *
 * <p>Walked on M5 candles. On each candle, in this order: open positions are checked against its low and high —
 * when one candle reaches both the stop and the take profit the stop is assumed (the worse case; counted as
 * {@link Trade#ambiguous()}), a stop gapped through is filled at the open; then sell alerts closing on that candle
 * close every signal-exit position at their price; then buy alerts closing on it open positions at their price. A
 * position is checked only on candles after the one it opened on. Still open at the end: closed at the last close.
 *
 * <p>The size of each new position is {@code size × policy.multiplier(...)}, the policy seeing only trades closed
 * before the entry — the hook for the scouts. A multiplier of 0 still opens the position, at size 0: a virtual scout
 * whose result is known but costs nothing; a negative one skips the alert. Fees: {@code feePct} of the notional per
 * side.
 */
public final class SignalTradeSimulator {

    public enum Model { ONE_AT_A_TIME, EACH_ALERT }

    public enum Reason { TP, SL, SIGNAL, END }

    /** One M5 candle; times in epoch ms, {@code closeMs} exclusive end like the signals' times. */
    public record Candle(long openMs, long closeMs, double open, double high, double low, double close) {}

    /** A buy or a sell alert at the close of its entry candle. {@code cycle} groups buys of one cycle (−1 for sells). */
    public record Alert(long timeMs, double price, int cycle) {}

    /** {@code tpPct} NaN means: exit at the next sell alert (the stop still applies). */
    public record Settings(Model model, double tpPct, double slPct, double feePct, double size, int maxOpen) {
        public Settings {
            if (slPct <= 0 || size <= 0 || maxOpen < 1 || !(Double.isNaN(tpPct) || tpPct > 0)) {
                throw new IllegalArgumentException("need a positive stop, size, maxOpen and take profit (or NaN)");
            }
        }

        public boolean exitOnSignal() {
            return Double.isNaN(tpPct);
        }
    }

    /** Sizes a new position: 1 is the full size; sees only trades closed before {@code entryMs}, in exit order. */
    @FunctionalInterface
    public interface SizePolicy {
        double multiplier(long entryMs, List<Trade> closedBefore);

        SizePolicy FULL = (t, closed) -> 1;
    }

    public record Trade(long entryMs, double entryPrice, int cycle, double size, long exitMs, double exitPrice,
                        Reason reason, boolean ambiguous, double feePct) {

        /** Result in % of the position, after fees on both sides. */
        public double netPct() {
            return (exitPrice / entryPrice - 1) * 100 - feePct * (1 + exitPrice / entryPrice);
        }

        /** Result in % of equity: the position's result times its size. */
        public double equityPct() {
            return netPct() * size;
        }

        public boolean loss() {
            return netPct() < 0;
        }
    }

    private final Settings settings;
    private final SizePolicy policy;

    public SignalTradeSimulator(Settings settings, SizePolicy policy) {
        this.settings = settings;
        this.policy = policy;
    }

    public List<Trade> run(List<Candle> candles, List<Alert> buys, List<Alert> sells) {
        List<Alert> b = buys.stream().sorted(Comparator.comparingLong(Alert::timeMs)).toList();
        List<Alert> s = sells.stream().sorted(Comparator.comparingLong(Alert::timeMs)).toList();
        List<Trade> closed = new ArrayList<>();
        List<Open> open = new ArrayList<>();
        int bi = 0;
        int si = 0;
        for (Candle k : candles) {
            // 1. stops and take profits, on positions opened before this candle
            for (var it = open.iterator(); it.hasNext(); ) {
                Open p = it.next();
                if (p.entryMs > k.openMs()) {
                    continue;
                }
                double sl = p.entryPrice * (1 - settings.slPct() / 100);
                double tp = settings.exitOnSignal() ? Double.NaN : p.entryPrice * (1 + settings.tpPct() / 100);
                boolean hitSl = k.low() <= sl;
                boolean hitTp = !Double.isNaN(tp) && k.high() >= tp;
                if (hitSl) {
                    closed.add(p.close(k.closeMs(), Math.min(sl, k.open()), Reason.SL, hitTp));
                    it.remove();
                } else if (hitTp) {
                    closed.add(p.close(k.closeMs(), tp, Reason.TP, false));
                    it.remove();
                }
            }
            // 2. sell alerts on this candle
            while (si < s.size() && s.get(si).timeMs() <= k.closeMs()) {
                Alert a = s.get(si++);
                if (!settings.exitOnSignal()) {
                    continue;
                }
                for (var it = open.iterator(); it.hasNext(); ) {
                    Open p = it.next();
                    if (p.entryMs < a.timeMs()) {
                        closed.add(p.close(a.timeMs(), a.price(), Reason.SIGNAL, false));
                        it.remove();
                    }
                }
            }
            // 3. buy alerts on this candle
            while (bi < b.size() && b.get(bi).timeMs() <= k.closeMs()) {
                Alert a = b.get(bi++);
                int limit = settings.model() == Model.ONE_AT_A_TIME ? 1 : settings.maxOpen();
                if (open.size() >= limit) {
                    continue;
                }
                closed.sort(Comparator.comparingLong(Trade::exitMs));
                double m = policy.multiplier(a.timeMs(), List.copyOf(closed));
                if (m < 0) {
                    continue;
                }
                open.add(new Open(a.timeMs(), a.price(), a.cycle(), settings.size() * m));
            }
        }
        if (!candles.isEmpty()) {
            Candle last = candles.getLast();
            for (Open p : open) {
                closed.add(p.close(last.closeMs(), last.close(), Reason.END, false));
            }
        }
        closed.sort(Comparator.comparingLong(Trade::entryMs));
        return closed;
    }

    private final class Open {
        final long entryMs;
        final double entryPrice;
        final int cycle;
        final double size;

        Open(long entryMs, double entryPrice, int cycle, double size) {
            this.entryMs = entryMs;
            this.entryPrice = entryPrice;
            this.cycle = cycle;
            this.size = size;
        }

        Trade close(long exitMs, double exitPrice, Reason reason, boolean ambiguous) {
            return new Trade(entryMs, entryPrice, cycle, size, exitMs, exitPrice, reason, ambiguous, settings.feePct());
        }
    }
}
