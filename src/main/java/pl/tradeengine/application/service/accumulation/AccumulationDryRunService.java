package pl.tradeengine.application.service.accumulation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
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
import java.util.Deque;
import java.util.List;
import java.util.Optional;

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
    private final DryRunSignals signals;
    private final Deque<Action> journal = new ArrayDeque<>();
    private final Deque<Zone> zones = new ArrayDeque<>();
    private AccumulationLedger ledger;
    private boolean warned;

    public AccumulationDryRunService(Settings settings, AccumulationLedgerStore store, AccumulationTradeRepository trades,
                                     NotificationPublisher publisher, Clock clock) {
        this.settings = settings;
        this.store = store;
        this.trades = trades;
        this.publisher = publisher;
        this.clock = clock;
        this.signals = new DryRunSignals(settings.symbol(), settings.buy(), settings.sell(), settings.variant(),
                new DryRunSignals.Handler() {
                    @Override
                    public void entryClosed(Instant closeTime, AccumulationRule.Bar bar) {
                        account(closeTime, bar);
                    }

                    @Override
                    public void signal(boolean buy, AccumulationRule.Signal signal, Instant closeTime) {
                        act(buy, signal, closeTime);
                    }

                    @Override
                    public void zone(Zone zone, Instant closeTime) {
                        announce(zone, closeTime);
                    }

                    @Override
                    public void live(String how) {
                        goLive(how);
                    }
                });
    }

    @Override
    public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        signals.warmUp(symbol, timeframe, history);
    }

    @Override
    public void onClosed(Candle candle) {
        signals.onClosed(candle);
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
        return DryRunSignals.hlc3(c.high(), c.low(), c.close());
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

    private void goLive(String how) {
        boolean fresh = false;
        Optional<AccumulationLedger.State> saved = store.load();
        AccumulationLedger.State state = saved.orElse(null);
        if (state == null) {
            state = AccumulationLedger.State.start(settings.ledger().startCapital(), clock.instant());
            store.save(state);
            fresh = true;
        }
        ledger = new AccumulationLedger(settings.ledger(), state);
        publisher.send(DryRunMessages.started(settings, ledger, signals.lastPrice(), fresh, how, signals.buyCycle(), signals.sellCycle()));
    }
}
