package pl.tradeengine.application.service.accumulation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.accumulation.AccumulationLedgerStore;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The momentum accumulation run dry on live candles: the buy rule (e.g. H4 &gt; M15 &gt; M5 below −60/−50) and the sell
 * rule (its mirror, e.g. D1 &gt; M15 &gt; M5 above +40/+40) drive a virtual {@link AccumulationLedger} sized by the floor
 * budget (buy more towards an assumed floor, leverage cap at purchase, a sale repays the loan); every buy and sale goes
 * to Telegram with the account after it. On every closed entry candle the account also pays funding, takes a planned
 * top-up when the price reaches it, warns when liquidation gets close and is liquidated (virtually) at the candle low.
 * No orders — the point is to see the plan on live signals before any money is involved.
 *
 * <ul>
 *     <li><b>Warm-up</b> builds state and emits nothing: the histories of the needed timeframes are merged in time order
 *     (entry before window before context at the same instant) and replayed through both rules, so a restart picks up
 *     the cycle and window it was in.</li>
 *     <li><b>Live</b>: candles arrive M5 first, then the timeframes built from it at the same instant — exactly the
 *     order the rule needs. A signal from a candle closed more than {@code maxSignalDelay} ago (a gap filled late) is
 *     logged and not acted on, as a real bot could not have acted on it either.</li>
 *     <li><b>Zones</b>: a cycle opening or closing on a context close sends its own message (the buy zone on e.g. H4,
 *     the sell zone on D1), after the trades of that instant — a buy at the closing candle still belongs to the
 *     cycle. The same staleness rule applies; the warm-up announces nothing, the start message says whether a cycle
 *     is running.</li>
 *     <li>The account survives restarts through {@link AccumulationLedgerStore}; the rules' state comes back from the
 *     candles. Every signal acted on — executed or skipped — is kept as history in {@link AccumulationTradeRepository}
 *     under the run's {@code variant}; a failed write is logged and never stops the run.</li>
 *     <li><b>Intervals the collection does not deliver</b> (e.g. M10, see {@link DryRunInterval}) are built here from the
 *     M5 candles: a bucket is emitted when its last M5 closes, right after that M5 — so at one instant the order stays
 *     entry, window, context. A bucket with a missing M5 (a start mid-bucket, a gap) is dropped, not emitted short.
 *     Several dry runs can listen side by side, each with its own variant, account and state file.</li>
 * </ul>
 * Not thread-safe: called by the candle collection thread only.
 */
public class AccumulationDryRunService implements ClosedCandleListener {

    private static final Logger log = LoggerFactory.getLogger(AccumulationDryRunService.class);
    private static final int JOURNAL_SIZE = 500;

    /** One side of the rule; for selling the {@code config} is in mirrored terms (levels negative). */
    public record Side(DryRunInterval context, DryRunInterval window, DryRunInterval entry, AccumulationRule.Config config) {

        public Side(Timeframe context, Timeframe window, Timeframe entry, AccumulationRule.Config config) {
            this(DryRunInterval.of(context), DryRunInterval.of(window), DryRunInterval.of(entry), config);
        }
    }

    /**
     * {@code liquidationWarningPct}: a warning once the price is less than this % above the liquidation price.
     * {@code variant} names the run in its history rows (e.g. {@code H4}, {@code H8}).
     */
    public record Settings(Symbol symbol, Side buy, Side sell, AccumulationLedger.Settings ledger, Duration maxSignalDelay,
                           double liquidationWarningPct, String variant) {

        public Settings(Symbol symbol, Side buy, Side sell, AccumulationLedger.Settings ledger, Duration maxSignalDelay,
                        double liquidationWarningPct) {
            this(symbol, buy, sell, ledger, maxSignalDelay, liquidationWarningPct, "H4");
        }
    }

    private static final DryRunInterval M5 = DryRunInterval.of(Timeframe.M5);

    /** A signal and what the ledger did with it. {@code price} is real for both sides. */
    public record Action(boolean buy, Instant time, double price, AccumulationRule.Signal signal, AccumulationLedger.Fill fill) {}

    /**
     * A buy ({@code buy}) or sell zone that opened or closed at the close of a context candle. {@code price} is that
     * candle's real close; {@code cycle} is as the rule sees it, i.e. mirrored for a sell zone.
     */
    public record Zone(boolean buy, boolean opened, Instant time, double price, AccumulationRule.Cycle cycle) {}

    private final Settings settings;
    private final AccumulationLedgerStore store;
    private final AccumulationTradeRepository trades;
    private final NotificationPublisher publisher;
    private final Clock clock;
    private final Set<DryRunInterval> needed;
    private final List<Bucket> derived = new ArrayList<>();
    private final AccumulationRule buyRule;
    private final AccumulationRule sellRule;
    private final Map<DryRunInterval, WaveTrendIndicator> waveTrends = new HashMap<>();
    private final Map<DryRunInterval, Instant> lastOpen = new HashMap<>();
    private final Map<DryRunInterval, List<TimedBar>> warmUpBars = new HashMap<>();
    private final Deque<Action> journal = new ArrayDeque<>();
    private final Deque<Zone> zones = new ArrayDeque<>();
    private AccumulationLedger ledger;
    private boolean live;
    private double lastPrice = Double.NaN;
    private boolean warned;

    public AccumulationDryRunService(Settings settings, AccumulationLedgerStore store, AccumulationTradeRepository trades,
                                     NotificationPublisher publisher, Clock clock) {
        this.settings = settings;
        this.store = store;
        this.trades = trades;
        this.publisher = publisher;
        this.clock = clock;
        this.needed = new LinkedHashSet<>(List.of(settings.buy().context(), settings.buy().window(), settings.buy().entry(),
                settings.sell().context(), settings.sell().window(), settings.sell().entry()));
        this.buyRule = new AccumulationRule(settings.buy().config());
        this.sellRule = new AccumulationRule(settings.sell().config());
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

    @Override
    public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        if (live || !settings.symbol().equals(symbol)) {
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

    @Override
    public void onClosed(Candle candle) {
        if (!settings.symbol().equals(candle.symbol())) {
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
                    settings.variant(), warmUpBars.size(), needed.size());
            replay();
            goLive("bez pełnej rozgrzewki");
        }
        AccumulationRule.Bar bar = advance(tf, open, close, high, low, closePrice);
        if (bar == null) {
            return;
        }
        if (tf.equals(settings.buy().entry())) {
            lastPrice = bar.close();
            account(close, bar);
        }
        Optional<AccumulationRule.Signal> sale = tf.equals(settings.sell().entry()) ? sellRule.onEntry(bar.mirrored()) : Optional.empty();
        Optional<AccumulationRule.Signal> purchase = tf.equals(settings.buy().entry()) ? buyRule.onEntry(bar) : Optional.empty();
        if (tf.equals(settings.buy().window())) {
            buyRule.onWindow(bar);
        }
        if (tf.equals(settings.sell().window())) {
            sellRule.onWindow(bar.mirrored());
        }
        List<Zone> changed = new ArrayList<>();
        if (tf.equals(settings.buy().context())) {
            Marks before = Marks.of(buyRule);
            buyRule.onContext(bar);
            changed.addAll(zoneChanges(true, buyRule, before, bar));
        }
        if (tf.equals(settings.sell().context())) {
            Marks before = Marks.of(sellRule);
            sellRule.onContext(bar.mirrored());
            changed.addAll(zoneChanges(false, sellRule, before, bar));
        }
        // At the same instant the sale goes first: its dollars are then there for the buy. Zones after both — a buy at
        // the candle that closes a cycle still belongs to that cycle.
        sale.ifPresent(s -> act(false, s, close));
        purchase.ifPresent(s -> act(true, s, close));
        changed.forEach(z -> announce(z, close));
    }

    /**
     * What happens to the account on every closed entry candle, before any signal of it: funding for the candle,
     * liquidation at its low, planned top-ups at its close, a warning when liquidation gets close.
     */
    private void account(Instant closeTime, AccumulationRule.Bar bar) {
        if (ledger.state().liquidated()) {
            return;
        }
        boolean changed = ledger.accrueFunding(bar.close(), settings.buy().entry().duration()) > 0;
        Optional<AccumulationLedger.Snapshot> liquidated = ledger.liquidateIfBelow(bar.low(), closeTime);
        if (liquidated.isPresent()) {
            store.save(ledger.state());
            publisher.send(DryRunMessages.liquidated(settings, liquidated.get(), ledger.state()));
            return;
        }
        for (Optional<AccumulationLedger.TopUp> due = ledger.topUp(bar.close()); due.isPresent(); due = ledger.topUp(bar.close())) {
            changed = true;
            publisher.send(DryRunMessages.topUp(settings, due.get(), bar.close(), ledger.snapshot(bar.close())));
        }
        if (changed) {
            store.save(ledger.state());
        }
        double liq = ledger.liquidationPrice();
        double distance = liq > 0 ? (bar.close() - liq) / bar.close() * 100 : Double.POSITIVE_INFINITY;
        if (!warned && distance < settings.liquidationWarningPct()) {
            warned = true;
            publisher.send(DryRunMessages.liquidationWarning(settings, ledger.snapshot(bar.close()), bar.close(), distance));
        } else if (warned && distance > settings.liquidationWarningPct() + 5) {
            warned = false;   // a new warning only after the distance grew back by 5 points
        }
    }

    /** The latest zone openings and closings announced, oldest first. */
    public List<Zone> zones() {
        return List.copyOf(zones);
    }

    /** The latest actions, oldest first — for tests and a future status command. */
    public List<Action> journal() {
        return List.copyOf(journal);
    }

    public Optional<AccumulationLedger> ledger() {
        return Optional.ofNullable(ledger);
    }

    /** {@code (high + low + close) / 3} at 16 significant digits — not {@code PriceCandleUtils.hlc3}, which rounds. */
    public static BigDecimal hlc3(Candle c) {
        return hlc3(c.high(), c.low(), c.close());
    }

    private void act(boolean buy, AccumulationRule.Signal signal, Instant closeTime) {
        Duration late = Duration.between(closeTime, clock.instant());
        double price = buy ? signal.price() : 1 / signal.price();
        if (late.compareTo(settings.maxSignalDelay()) > 0) {
            log.info("Akumulacja na sucho {}: {} {} z {} pominięta — świeca zamknięta {} temu", settings.variant(),
                    buy ? "zakup" : "sprzedaż", price, signal.time(), late);
            return;
        }
        AccumulationLedger.Fill fill = buy ? ledger.buy(price, signal.time()) : ledger.sell(price, signal.time());
        if (fill.done()) {
            store.save(ledger.state());
        }
        Action action = new Action(buy, signal.time(), price, signal, fill);
        record(action);
        journal.addLast(action);
        if (journal.size() > JOURNAL_SIZE) {
            journal.removeFirst();
        }
        publisher.send(DryRunMessages.action(settings, action, ledger.state()));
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

    private void announce(Zone zone, Instant closeTime) {
        Duration late = Duration.between(closeTime, clock.instant());
        if (late.compareTo(settings.maxSignalDelay()) > 0) {
            log.info("Akumulacja na sucho {}: {} strefy {} (cykl {}) z {} bez wiadomości — świeca zamknięta {} temu", settings.variant(),
                    zone.opened() ? "otwarcie" : "zamknięcie", zone.buy() ? "zakupu" : "sprzedaży", zone.cycle().number(),
                    zone.time(), late);
            return;
        }
        zones.addLast(zone);
        if (zones.size() > JOURNAL_SIZE) {
            zones.removeFirst();
        }
        publisher.send(DryRunMessages.zone(settings, zone, ledger.snapshot(zone.price())));
    }

    private void record(Action a) {
        AccumulationLedger.Fill f = a.fill();
        AccumulationLedger.Snapshot after = f.after();
        double sign = a.buy() ? 1 : -1;   // a sale's wt1 comes from the mirrored rule
        AccumulationTrade trade = new AccumulationTrade(null, settings.symbol().code(), settings.variant(),
                a.buy() ? AccumulationTrade.Side.BUY : AccumulationTrade.Side.SELL, a.time(), a.signal().cycle(),
                a.signal().number(), money(a.price()), f.done(), f.done() ? null : f.reason(), money(f.btc()), money(f.usd()),
                sign * a.signal().contextWt1(), sign * a.signal().windowWt1(), sign * a.signal().entryWt1(),
                money(after.equity()), money(after.cash()), money(after.btc()), BigDecimal.ZERO, after.leverage(),
                clock.instant());
        try {
            trades.save(trade);
        } catch (RuntimeException e) {
            log.error("Akumulacja na sucho: nie zapisano historii {} z {}: {}", trade.side(), trade.signalTime(), e.toString(), e);
        }
    }

    private static BigDecimal money(double v) {
        return new BigDecimal(v, MathContext.DECIMAL64).setScale(18, RoundingMode.HALF_UP);
    }

    private void replay() {
        List<TimedBar> all = new ArrayList<>();
        warmUpBars.values().forEach(all::addAll);
        all.sort(Comparator.comparing((TimedBar t) -> t.bar().closeTime())
                .thenComparing(t -> t.interval().duration()));
        for (TimedBar t : all) {
            AccumulationRule.Bar bar = t.bar();
            DryRunInterval tf = t.interval();
            if (tf.equals(settings.sell().entry())) {
                sellRule.onEntry(bar.mirrored());
            }
            if (tf.equals(settings.buy().entry())) {
                buyRule.onEntry(bar);
                lastPrice = bar.close();
            }
            if (tf.equals(settings.buy().window())) {
                buyRule.onWindow(bar);
            }
            if (tf.equals(settings.sell().window())) {
                sellRule.onWindow(bar.mirrored());
            }
            if (tf.equals(settings.buy().context())) {
                buyRule.onContext(bar);
            }
            if (tf.equals(settings.sell().context())) {
                sellRule.onContext(bar.mirrored());
            }
        }
        warmUpBars.clear();
    }

    private void goLive(String how) {
        live = true;
        boolean fresh = false;
        Optional<AccumulationLedger.State> saved = store.load();
        AccumulationLedger.State state = saved.orElse(null);
        if (state == null) {
            state = AccumulationLedger.State.start(settings.ledger().startCapital(), clock.instant());
            store.save(state);
            fresh = true;
        }
        ledger = new AccumulationLedger(settings.ledger(), state);
        publisher.send(DryRunMessages.started(settings, ledger, lastPrice, fresh, how, buyRule.current(), sellRule.current()));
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

    private static BigDecimal hlc3(BigDecimal high, BigDecimal low, BigDecimal close) {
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
