package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.domain.accumulation.AccumulationRule;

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
 * <p>The rule itself lives in {@link AccumulationRule}, shared with the live dry run. Rules, every one evaluated on
 * closed candles only:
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

    /** Replays the three series through {@link AccumulationRule} — the same rule the live dry run uses. */
    public Result run(List<Bar> entry, List<Bar> window, List<Bar> context) {
        return run(entry, window, context, null);
    }

    /**
     * The same, with a {@link AccumulationRule.Gate} asked for every entry candle (research filters). The gate must
     * look only at data closed by the entry candle's open — the non-repainting order the rule itself keeps.
     */
    public Result run(List<Bar> entry, List<Bar> window, List<Bar> context,
                      java.util.function.Function<Bar, AccumulationRule.Gate> gate) {
        List<Event> events = new ArrayList<>(entry.size() + window.size() + context.size());
        entry.forEach(b -> events.add(new Event(Layer.ENTRY, b)));
        window.forEach(b -> events.add(new Event(Layer.WINDOW, b)));
        context.forEach(b -> events.add(new Event(Layer.CONTEXT, b)));
        events.sort(Comparator.comparing((Event e) -> e.bar().closeTime()).thenComparing(Event::layer));

        AccumulationRule rule = new AccumulationRule(new AccumulationRule.Config(config.contextBelow(),
                config.windowBelow(), config.minDropPct(), config.contextBarsAfterTrough()));
        for (Event e : events) {
            AccumulationRule.Bar bar = toRule(e.bar());
            switch (e.layer()) {
                case ENTRY -> {
                    if (gate == null) {
                        rule.onEntry(bar);
                    } else {
                        rule.onEntry(bar, gate.apply(e.bar()));
                    }
                }
                case WINDOW -> rule.onWindow(bar);
                case CONTEXT -> rule.onContext(bar);
            }
        }
        return new Result(rule.cycles().stream().map(MomentumAccumulationSimulator::fromRule).toList());
    }

    private static AccumulationRule.Bar toRule(Bar b) {
        return new AccumulationRule.Bar(b.openTime().toInstant(), b.closeTime().toInstant(), b.high(), b.low(), b.close(),
                b.wt1(), b.wt2(), b.crossUp(), b.crossDown());
    }

    private static Cycle fromRule(AccumulationRule.Cycle c) {
        return new Cycle(c.number(), utc(c.start()), utc(c.contextTrough()), utc(c.end()), c.startContextWt1(),
                c.lowestContextWt1(), c.high(), c.low(), c.signals().stream().map(s -> new Buy(s.cycle(), s.number(),
                utc(s.barOpen()), utc(s.time()), s.price(), s.low(), s.contextWt1(), s.windowWt1(), s.entryWt1())).toList());
    }

    private static ZonedDateTime utc(java.time.Instant t) {
        return t == null ? null : t.atZone(java.time.ZoneOffset.UTC);
    }
}
