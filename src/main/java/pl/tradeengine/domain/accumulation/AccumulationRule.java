package pl.tradeengine.domain.accumulation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The momentum accumulation rule as an incremental state machine on WaveTrend wt1 („chmura”) over three
 * timeframes: a <b>context</b> (e.g. H4), a <b>window</b> (e.g. M15) and an <b>entry</b> (e.g. M5). The backtest
 * replays history through it and the live dry run feeds it closed candles — one rule, one behaviour.
 *
 * <p>Rules, every one on closed candles only:
 * <ul>
 *     <li><b>cycle (context)</b> — starts on a context close with {@code wt1 < contextBelow} in a falling wave
 *     ({@code wt1 < wt2}); ends {@code contextBarsAfterTrough} context closes after the first context trough
 *     (wt1 crossing wt2 up). Buys are still allowed during those closes. If the closing candle is again below
 *     {@code contextBelow} and falling, the next cycle starts on it;</li>
 *     <li><b>window</b> — opens when a window wave that is falling (since its last cross down) closes with
 *     {@code wt1 < windowBelow}, closes at that wave's trough. Tracked regardless of the cycle;</li>
 *     <li><b>signal (entry)</b> — the first entry trough (cross up, any depth) while a cycle is on and the window is
 *     open, at the entry close. At most one per window; from the second signal of a cycle on only at a price at
 *     least {@code minDropPct} below the previous one of that cycle.</li>
 * </ul>
 *
 * <p>Callers must feed candles closing at the same instant entry first, then window, then context — that is the
 * non-repainting order (an entry candle sees only window/context candles closed by its open), and the order in
 * which candle collection emits them. Selling at peaks is the same rule on mirrored data (prices 1/p, wt
 * negated, crosses swapped). Not thread-safe.
 */
public final class AccumulationRule {

    public record Config(double contextBelow, double windowBelow, double minDropPct, int contextBarsAfterTrough) {
        public Config {
            if (minDropPct < 0 || contextBarsAfterTrough < 0) {
                throw new IllegalArgumentException("minDropPct and contextBarsAfterTrough cannot be negative");
            }
        }
    }

    /** One closed candle with its WaveTrend state. */
    public record Bar(Instant openTime, Instant closeTime, double high, double low, double close,
                      double wt1, double wt2, boolean crossUp, boolean crossDown) {
        public Bar {
            Objects.requireNonNull(openTime, "openTime");
            Objects.requireNonNull(closeTime, "closeTime");
        }

        /** The same candle in the mirrored world: prices 1/p, oscillator negated, crosses swapped. */
        public Bar mirrored() {
            return new Bar(openTime, closeTime, 1 / low, 1 / high, 1 / close, -wt1, -wt2, crossDown, crossUp);
        }
    }

    /** A signal at the close of an entry trough, with wt1 of the last closed candle of each layer. */
    public record Signal(int cycle, int number, Instant barOpen, Instant time, double price, double low,
                         double contextWt1, double windowWt1, double entryWt1) {}

    /** A finished (or, at the end, still running) cycle. {@code contextTrough}/{@code end} may be null. */
    public record Cycle(int number, Instant start, Instant contextTrough, Instant end, double startContextWt1,
                        double lowestContextWt1, double high, double low, List<Signal> signals) {}

    private final Config config;
    private final List<Cycle> finished = new ArrayList<>();

    private CycleState cycle;
    private Bar lastContext;
    private Boolean windowFalling;
    private boolean windowOpen;
    private boolean windowUsed;
    private Bar lastWindow;

    public AccumulationRule(Config config) {
        this.config = config;
    }

    public void onContext(Bar bar) {
        lastContext = bar;
        if (cycle != null) {
            cycle.lowestContextWt1 = Math.min(cycle.lowestContextWt1, bar.wt1());
            if (cycle.contextTrough == null && bar.crossUp()) {
                cycle.contextTrough = bar.closeTime();
                cycle.barsAfterTrough = 0;
            } else if (cycle.contextTrough != null) {
                cycle.barsAfterTrough++;
            }
            if (cycle.contextTrough != null && cycle.barsAfterTrough >= config.contextBarsAfterTrough()) {
                finished.add(cycle.build(bar.closeTime()));
                cycle = null;
            }
        }
        if (cycle == null && bar.wt1() < config.contextBelow() && bar.wt1() < bar.wt2()) {
            cycle = new CycleState(finished.size() + 1, bar);
        }
    }

    public void onWindow(Bar bar) {
        lastWindow = bar;
        if (windowFalling == null) {
            windowFalling = bar.wt1() < bar.wt2();
        }
        if (bar.crossUp()) {
            windowFalling = false;
            windowOpen = false;
            return;
        }
        if (bar.crossDown()) {
            windowFalling = true;
        }
        if (windowFalling && !windowOpen && bar.wt1() < config.windowBelow()) {
            windowOpen = true;
            windowUsed = false;
        }
    }

    /**
     * An extra condition on one entry candle, set by the caller (research: a higher-timeframe bias, a spacing from
     * ATR). {@code open == false} gives no signal and leaves the window unused, so a later entry trough in the same
     * window can still buy; {@code minDropPct} replaces the configured spacing for this candle.
     */
    public record Gate(boolean open, double minDropPct) {}

    public Optional<Signal> onEntry(Bar bar) {
        return onEntry(bar, new Gate(true, config.minDropPct()));
    }

    public Optional<Signal> onEntry(Bar bar, Gate gate) {
        if (cycle == null) {
            return Optional.empty();
        }
        cycle.high = Math.max(cycle.high, bar.high());
        cycle.low = Math.min(cycle.low, bar.low());
        if (!bar.crossUp() || !windowOpen || windowUsed || !gate.open()) {
            return Optional.empty();
        }
        Double last = cycle.signals.isEmpty() ? null : cycle.signals.getLast().price();
        if (last != null && bar.close() > last * (1 - gate.minDropPct() / 100)) {
            return Optional.empty();
        }
        windowUsed = true;
        Signal signal = new Signal(cycle.number, cycle.signals.size() + 1, bar.openTime(), bar.closeTime(), bar.close(),
                bar.low(), lastContext.wt1(), lastWindow.wt1(), bar.wt1());
        cycle.signals.add(signal);
        return Optional.of(signal);
    }

    /** Every cycle so far, the running one (if any) last with a null end. */
    public List<Cycle> cycles() {
        List<Cycle> all = new ArrayList<>(finished);
        if (cycle != null) {
            all.add(cycle.build(null));
        }
        return all;
    }

    /** The running cycle, if any — a copy, its end null. */
    public Optional<Cycle> current() {
        return cycle == null ? Optional.empty() : Optional.of(cycle.build(null));
    }

    /**
     * The cycle that finished last, if any. A context close can end one cycle and start the next, so a caller watching
     * for changes compares numbers of both this and {@link #current()}, not {@link #inCycle()}.
     */
    public Optional<Cycle> lastFinished() {
        return finished.isEmpty() ? Optional.empty() : Optional.of(finished.getLast());
    }

    /** Whether a cycle is running now. */
    public boolean inCycle() {
        return cycle != null;
    }

    private static final class CycleState {
        final int number;
        final Instant start;
        final double startContextWt1;
        double lowestContextWt1;
        Instant contextTrough;
        int barsAfterTrough;
        double high = Double.NEGATIVE_INFINITY;
        double low = Double.POSITIVE_INFINITY;
        final List<Signal> signals = new ArrayList<>();

        CycleState(int number, Bar startBar) {
            this.number = number;
            this.start = startBar.closeTime();
            this.startContextWt1 = startBar.wt1();
            this.lowestContextWt1 = startBar.wt1();
        }

        Cycle build(Instant end) {
            return new Cycle(number, start, contextTrough, end, startContextWt1, lowestContextWt1,
                    high == Double.NEGATIVE_INFINITY ? Double.NaN : high,
                    low == Double.POSITIVE_INFINITY ? Double.NaN : low, List.copyOf(signals));
        }
    }
}
