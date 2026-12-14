package pl.tradeengine.application.service.accumulation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Zone;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The signal half of a momentum accumulation dry run, shared by every kind of virtual account: the buy rule and its
 * mirrored sell rule on live candles, the warm-up replay, intervals built from M5 ({@link DryRunInterval}) and zone
 * changes. What happens to money is the {@link Handler}'s business — the floor-budget account
 * ({@link AccumulationDryRunService}) or HODL with an overlay ({@link OverlayDryRunService}).
 *
 * <p>Order at one instant (the non-repainting order, pinned by the dry run tests): the handler sees the entry candle
 * first ({@link Handler#entryClosed}), then the sale, then the buy, then the zones that changed on a context close.
 * The warm-up emits nothing; after it (or at the first live candle without one) {@link Handler#live} is called once.
 * Not thread-safe: called by the candle collection thread only.
 */
final class DryRunSignals {

    private static final Logger log = LoggerFactory.getLogger(DryRunSignals.class);
    private static final DryRunInterval M5 = DryRunInterval.of(Timeframe.M5);

    /** What a dry run does with the signals. */
    interface Handler {

        /** Every closed entry candle of the buy side, live only, before any signal of its instant. */
        void entryClosed(Instant closeTime, AccumulationRule.Bar bar);

        /** A signal; for a sale still in mirrored terms (its price is 1/p). */
        void signal(boolean buy, AccumulationRule.Signal signal, Instant closeTime);

        void zone(Zone zone, Instant closeTime);

        /** Once, when the warm-up is over (or skipped): {@code how} says which. */
        void live(String how);
    }

    private final Symbol symbol;
    private final Side buy;
    private final Side sell;
    private final String variant;
    private final Handler handler;
    private final Set<DryRunInterval> needed;
    private final List<Bucket> derived = new ArrayList<>();
    private final AccumulationRule buyRule;
    private final AccumulationRule sellRule;
    private final Map<DryRunInterval, WaveTrendIndicator> waveTrends = new HashMap<>();
    private final Map<DryRunInterval, Instant> lastOpen = new HashMap<>();
    private final Map<DryRunInterval, List<TimedBar>> warmUpBars = new HashMap<>();
    private boolean live;
    private double lastPrice = Double.NaN;

    DryRunSignals(Symbol symbol, Side buy, Side sell, String variant, Handler handler) {
        this.symbol = symbol;
        this.buy = buy;
        this.sell = sell;
        this.variant = variant;
        this.handler = handler;
        this.needed = new LinkedHashSet<>(List.of(buy.context(), buy.window(), buy.entry(), sell.context(), sell.window(),
                sell.entry()));
        this.buyRule = new AccumulationRule(buy.config());
        this.sellRule = new AccumulationRule(sell.config());
        needed.forEach(i -> waveTrends.put(i, new WaveTrendIndicator(9, 12, 3)));
        for (DryRunInterval i : needed) {
            if (i.derived()) {
                long m5 = M5.duration().toMillis();
                if (i.duration().toMillis() % m5 != 0 || i.duration().toMillis() <= m5) {
                    throw new IllegalArgumentException(i + " cannot be built from M5 candles");
                }
                derived.add(new Bucket(i));
            }
        }
    }

    /** The last close of the buy side's entry interval seen (warm-up included); NaN before any. */
    double lastPrice() {
        return lastPrice;
    }

    Optional<AccumulationRule.Cycle> buyCycle() {
        return buyRule.current();
    }

    Optional<AccumulationRule.Cycle> sellCycle() {
        return sellRule.current();
    }

    void warmUp(Symbol s, Timeframe timeframe, List<Candle> history) {
        if (live || !symbol.equals(s)) {
            return;
        }
        DryRunInterval interval = DryRunInterval.of(timeframe);
        if (needed.contains(interval)) {
            List<TimedBar> bars = new ArrayList<>();
            for (Candle c : history) {
                AccumulationRule.Bar bar = advance(interval, c.openTime(), c.closeTime(), c.high(), c.low(), c.close());
                if (bar != null) {
                    bars.add(new TimedBar(interval, bar));
                }
            }
            warmUpBars.put(interval, bars);
        }
        if (timeframe == Timeframe.M5) {
            for (Bucket b : derived) {
                List<TimedBar> bars = new ArrayList<>();
                for (Candle c : history) {
                    b.add(c).map(k -> advance(b.interval, k.open, k.close, k.high, k.low, k.closePrice))
                            .ifPresent(bar -> bars.add(new TimedBar(b.interval, bar)));
                }
                warmUpBars.put(b.interval, bars);
            }
        }
        if (!warmUpBars.isEmpty() && warmUpBars.keySet().containsAll(needed)) {
            replay();
            goLive("po rozgrzewce");
        }
    }

    void onClosed(Candle candle) {
        if (!symbol.equals(candle.symbol())) {
            return;
        }
        DryRunInterval interval = DryRunInterval.of(candle.timeframe());
        if (needed.contains(interval)) {
            process(interval, candle.openTime(), candle.closeTime(), candle.high(), candle.low(), candle.close());
        }
        if (candle.timeframe() == Timeframe.M5) {
            for (Bucket b : derived) {
                b.add(candle).ifPresent(k -> process(b.interval, k.open, k.close, k.high, k.low, k.closePrice));
            }
        }
    }

    private void process(DryRunInterval tf, Instant open, Instant close, BigDecimal high, BigDecimal low, BigDecimal closePrice) {
        if (!live) {
            // No (complete) warm-up came — start anyway, the indicators warm up on the fly.
            log.warn("Akumulacja na sucho {}: brak pełnej rozgrzewki ({} z {} interwałów), start na zimno",
                    variant, warmUpBars.size(), needed.size());
            replay();
            goLive("bez pełnej rozgrzewki");
        }
        AccumulationRule.Bar bar = advance(tf, open, close, high, low, closePrice);
        if (bar == null) {
            return;
        }
        if (tf.equals(buy.entry())) {
            lastPrice = bar.close();
            handler.entryClosed(close, bar);
        }
        Optional<AccumulationRule.Signal> sale = tf.equals(sell.entry()) ? sellRule.onEntry(bar.mirrored()) : Optional.empty();
        Optional<AccumulationRule.Signal> purchase = tf.equals(buy.entry()) ? buyRule.onEntry(bar) : Optional.empty();
        if (tf.equals(buy.window())) {
            buyRule.onWindow(bar);
        }
        if (tf.equals(sell.window())) {
            sellRule.onWindow(bar.mirrored());
        }
        List<Zone> changed = new ArrayList<>();
        if (tf.equals(buy.context())) {
            Marks before = Marks.of(buyRule);
            buyRule.onContext(bar);
            changed.addAll(zoneChanges(true, buyRule, before, bar));
        }
        if (tf.equals(sell.context())) {
            Marks before = Marks.of(sellRule);
            sellRule.onContext(bar.mirrored());
            changed.addAll(zoneChanges(false, sellRule, before, bar));
        }
        // At the same instant the sale goes first: its dollars are then there for the buy. Zones after both — a buy at
        // the candle that closes a cycle still belongs to that cycle.
        sale.ifPresent(s -> handler.signal(false, s, close));
        purchase.ifPresent(s -> handler.signal(true, s, close));
        changed.forEach(z -> handler.zone(z, close));
    }

    /** A closed cycle first, then an opened one: a single context close can do both. */
    private static List<Zone> zoneChanges(boolean buy, AccumulationRule rule, Marks before, AccumulationRule.Bar bar) {
        List<Zone> changed = new ArrayList<>();
        rule.lastFinished().filter(c -> c.number() != before.finished())
                .ifPresent(c -> changed.add(new Zone(buy, false, bar.closeTime(), bar.close(), c)));
        rule.current().filter(c -> c.number() != before.running())
                .ifPresent(c -> changed.add(new Zone(buy, true, bar.closeTime(), bar.close(), c)));
        return changed;
    }

    private void replay() {
        List<TimedBar> all = new ArrayList<>();
        warmUpBars.values().forEach(all::addAll);
        all.sort(Comparator.comparing((TimedBar t) -> t.bar().closeTime())
                .thenComparing(t -> t.interval().duration()));
        for (TimedBar t : all) {
            AccumulationRule.Bar bar = t.bar();
            DryRunInterval tf = t.interval();
            if (tf.equals(sell.entry())) {
                sellRule.onEntry(bar.mirrored());
            }
            if (tf.equals(buy.entry())) {
                buyRule.onEntry(bar);
                lastPrice = bar.close();
            }
            if (tf.equals(buy.window())) {
                buyRule.onWindow(bar);
            }
            if (tf.equals(sell.window())) {
                sellRule.onWindow(bar.mirrored());
            }
            if (tf.equals(buy.context())) {
                buyRule.onContext(bar);
            }
            if (tf.equals(sell.context())) {
                sellRule.onContext(bar.mirrored());
            }
        }
        warmUpBars.clear();
    }

    private void goLive(String how) {
        live = true;
        handler.live(how);
    }

    /** WaveTrend on a closed candle; {@code null} for a candle not later than the last one of its interval. */
    private AccumulationRule.Bar advance(DryRunInterval interval, Instant open, Instant close, BigDecimal high, BigDecimal low,
                                         BigDecimal closePrice) {
        Instant previous = lastOpen.get(interval);
        if (previous != null && !open.isAfter(previous)) {
            return null;
        }
        lastOpen.put(interval, open);
        WaveTrendIndicator.WaveTrendResult w = waveTrends.get(interval).next(hlc3(high, low, closePrice));
        return new AccumulationRule.Bar(open, close, high.doubleValue(), low.doubleValue(), closePrice.doubleValue(),
                w.wt1(), w.wt2(), w.crossUp(), w.crossDown());
    }

    /** {@code (high + low + close) / 3} at 16 significant digits — not {@code PriceCandleUtils.hlc3}, which rounds. */
    static BigDecimal hlc3(BigDecimal high, BigDecimal low, BigDecimal close) {
        return high.add(low).add(close).divide(BigDecimal.valueOf(3), MathContext.DECIMAL64);
    }

    private record TimedBar(DryRunInterval interval, AccumulationRule.Bar bar) {}

    /** A candle of a derived interval. */
    private record Built(Instant open, Instant close, BigDecimal high, BigDecimal low, BigDecimal closePrice) {}

    /** Builds one derived interval from consecutive M5 candles; emits only complete buckets. */
    private static final class Bucket {
        final DryRunInterval interval;
        private Instant start;
        private Instant end;
        private Instant expectedNext;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal close;
        private boolean complete;

        Bucket(DryRunInterval interval) {
            this.interval = interval;
        }

        Optional<Built> add(Candle m5) {
            if (expectedNext != null && m5.openTime().isBefore(expectedNext)) {
                return Optional.empty();   // already seen
            }
            long size = interval.duration().toMillis();
            Instant bucketStart = Instant.ofEpochMilli(Math.floorDiv(m5.openTime().toEpochMilli(), size) * size);
            if (start == null || !bucketStart.equals(start)) {
                start = bucketStart;
                end = bucketStart.plus(interval.duration());
                complete = m5.openTime().equals(bucketStart);
                high = m5.high();
                low = m5.low();
            } else {
                complete &= m5.openTime().equals(expectedNext);
                high = high.max(m5.high());
                low = low.min(m5.low());
            }
            close = m5.close();
            expectedNext = m5.closeTime();
            if (!m5.closeTime().equals(end)) {
                return Optional.empty();
            }
            Built built = complete ? new Built(start, end, high, low, close) : null;
            start = null;
            return Optional.ofNullable(built);
        }
    }

    /** Numbers of the running and the last finished cycle, 0 for none. */
    private record Marks(int running, int finished) {
        static Marks of(AccumulationRule rule) {
            return new Marks(rule.current().map(AccumulationRule.Cycle::number).orElse(0),
                    rule.lastFinished().map(AccumulationRule.Cycle::number).orElse(0));
        }
    }
}
