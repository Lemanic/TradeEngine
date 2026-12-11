package pl.tradeengine.backtest.accumulation;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Long-only accumulation on WaveTrend wt1 („chmura”) across three timeframes — buys only, nothing is
 * sold and nothing is scored. Pure, no Spring and no repositories. The timeframes are whatever the
 * caller passes: a <b>context</b> (e.g. H4), a <b>window</b> (e.g. H1) and an <b>entry</b> (e.g. M5).
 *
 * <p>Rules, every one evaluated on closed candles only:
 * <ul>
 *     <li><b>accumulation cycle (context)</b> — starts on a context close with {@code wt1 < contextBelow}
 *     in a falling wave ({@code wt1 < wt2}); ends {@code contextBarsAfterTrough} context closes after
 *     the first context trough (wt1 crossing wt2 up) of the cycle. Buys are still allowed during those
 *     closes. If the closing candle itself is again below {@code contextBelow} and falling, the next
 *     cycle starts on it;</li>
 *     <li><b>buy window (window)</b> — opens when a window wave that is falling (since its last cross
 *     down) closes with {@code wt1 < windowBelow}, closes at that wave's trough (cross up). Tracked
 *     regardless of the cycle, so a window opened before the cycle started still counts;</li>
 *     <li><b>buy (entry)</b> — the first entry trough (cross up, any depth) while a cycle is on and the
 *     window is open, at the entry close. At most one buy per window, and from the second buy of a
 *     cycle on only at a price at least {@code minDropPct} below the previous buy of that cycle; a
 *     trough that is not low enough is skipped and the window waits for the next one.</li>
 * </ul>
 *
 * <p>Timing matches the non-repainting Pine pattern ({@code request.security(…, x[1],
 * lookahead_on)}): an entry candle sees only window/context candles closed by its open. Candles
 * closing at the same instant are therefore processed entry first, then window, then context.
 */
public final class MomentumAccumulationSimulator {

    public record Config(double contextBelow, double windowBelow, double minDropPct, int contextBarsAfterTrough) {
        public Config {
            if (minDropPct < 0 || contextBarsAfterTrough < 0) {
                throw new IllegalArgumentException("minDropPct and contextBarsAfterTrough cannot be negative");
            }
        }
    }

    /** One closed candle with the WaveTrend state on it; the crosses come from {@code WaveTrendIndicator}. */
    public record Bar(ZonedDateTime openTime, ZonedDateTime closeTime, double high, double low, double close,
                      double wt1, double wt2, boolean crossUp, boolean crossDown) {
        public Bar {
            Objects.requireNonNull(openTime, "openTime");
            Objects.requireNonNull(closeTime, "closeTime");
        }
    }

    /** A buy on the close of an entry trough, with wt1 of the last closed candle of each timeframe. */
    public record Buy(int cycle, int number, ZonedDateTime barOpen, ZonedDateTime time, double price, double low,
                      double contextWt1, double windowWt1, double entryWt1) {}

    /**
     * {@code contextTrough} is the close of the context cross up, {@code end} the close that ended the
     * cycle — both {@code null} while it is still running when the data ends. {@code high}/{@code low}
     * span the entry candles of the cycle.
     */
    public record Cycle(int number, ZonedDateTime start, ZonedDateTime contextTrough, ZonedDateTime end,
                        double startContextWt1, double lowestContextWt1, double high, double low, List<Buy> buys) {

        public boolean finished() {
            return end != null;
        }

        public double avgPrice() {
            return buys.stream().mapToDouble(Buy::price).average().orElse(Double.NaN);
        }
    }

    public record Result(List<Cycle> cycles) {
        public List<Buy> buys() {
            return cycles.stream().flatMap(c -> c.buys().stream()).toList();
        }
    }

    /** Declaration order is the processing order of candles closing at the same instant. */
    private enum Layer { ENTRY, WINDOW, CONTEXT }

    private record Event(Layer layer, Bar bar) {}

    private final Config config;

    public MomentumAccumulationSimulator(Config config) {
        this.config = config;
    }

    public Result run(List<Bar> entry, List<Bar> window, List<Bar> context) {
        List<Event> events = new ArrayList<>(entry.size() + window.size() + context.size());
        entry.forEach(b -> events.add(new Event(Layer.ENTRY, b)));
        window.forEach(b -> events.add(new Event(Layer.WINDOW, b)));
        context.forEach(b -> events.add(new Event(Layer.CONTEXT, b)));
        events.sort(Comparator.comparing((Event e) -> e.bar().closeTime()).thenComparing(Event::layer));

        Run run = new Run();
        for (Event e : events) {
            switch (e.layer()) {
                case ENTRY -> run.onEntry(e.bar());
                case WINDOW -> run.onWindow(e.bar());
                case CONTEXT -> run.onContext(e.bar());
            }
        }
        run.closeOpenCycle();
        return new Result(List.copyOf(run.cycles));
    }

    /** Mutable state of one pass. */
    private final class Run {
        final List<Cycle> cycles = new ArrayList<>();

        // context — the accumulation cycle
        CycleBuilder cycle;
        Bar lastContext;

        // window — the buy window
        Boolean windowFalling;
        boolean windowOpen;
        boolean windowBought;
        Bar lastWindow;

        void onContext(Bar bar) {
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
                    cycles.add(cycle.build(bar.closeTime()));
                    cycle = null;
                }
            }
            if (cycle == null && bar.wt1() < config.contextBelow() && bar.wt1() < bar.wt2()) {
                cycle = new CycleBuilder(cycles.size() + 1, bar);
            }
        }

        void onWindow(Bar bar) {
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
                windowBought = false;
            }
        }

        void onEntry(Bar bar) {
            if (cycle == null) {
                return;
            }
            cycle.high = Math.max(cycle.high, bar.high());
            cycle.low = Math.min(cycle.low, bar.low());
            if (!bar.crossUp() || !windowOpen || windowBought) {
                return;
            }
            Double last = cycle.lastBuyPrice();
            if (last != null && bar.close() > last * (1 - config.minDropPct() / 100)) {
                return;
            }
            windowBought = true;
            cycle.buys.add(new Buy(cycle.number, cycle.buys.size() + 1, bar.openTime(), bar.closeTime(), bar.close(),
                    bar.low(), lastContext.wt1(), lastWindow.wt1(), bar.wt1()));
        }

        void closeOpenCycle() {
            if (cycle != null) {
                cycles.add(cycle.build(null));
            }
        }
    }

    private static final class CycleBuilder {
        final int number;
        final ZonedDateTime start;
        final double startContextWt1;
        double lowestContextWt1;
        ZonedDateTime contextTrough;
        int barsAfterTrough;
        double high = Double.NEGATIVE_INFINITY;
        double low = Double.POSITIVE_INFINITY;
        final List<Buy> buys = new ArrayList<>();

        CycleBuilder(int number, Bar startBar) {
            this.number = number;
            this.start = startBar.closeTime();
            this.startContextWt1 = startBar.wt1();
            this.lowestContextWt1 = startBar.wt1();
        }

        Double lastBuyPrice() {
            return buys.isEmpty() ? null : buys.getLast().price();
        }

        Cycle build(ZonedDateTime end) {
            return new Cycle(number, start, contextTrough, end, startContextWt1, lowestContextWt1,
                    high == Double.NEGATIVE_INFINITY ? Double.NaN : high,
                    low == Double.POSITIVE_INFINITY ? Double.NaN : low, List.copyOf(buys));
        }
    }
}
