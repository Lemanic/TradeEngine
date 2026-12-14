package pl.tradeengine.application.service.accumulation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Zone;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.accumulation.OverlayLedger;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;
import pl.tradeengine.domain.port.accumulation.OverlayLedgerStore;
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
import java.util.Locale;
import java.util.Optional;

/**
 * HODL plus a leveraged overlay run dry on live candles ({@code docs/momentum-accumulation-research.md} 3.29, chosen for
 * TAO): the start capital buys the core at the first live price and holds it; buy signals borrow a packet more (up to
 * the cap), a sell signal or the take profit repays the loan by selling just enough coins. The signals are the same
 * machinery as {@link AccumulationDryRunService} ({@link DryRunSignals}); only the account differs ({@link OverlayLedger}).
 *
 * <ul>
 *     <li>On every closed entry candle, before its signals: the take profit at the candle high — only on candles that
 *     open at or after the last buy, so the buy's own candle never closes it — then funding on the loan, liquidation at
 *     the low, and a warning when liquidation gets close. These apply to late candles too: a resting take-profit order
 *     would have filled during a gap.</li>
 *     <li>A fresh account buys its core at the last price the warm-up saw, or at the first live entry close when there
 *     was no warm-up. The start price is what the account is compared with HODL from.</li>
 *     <li>History rows go to {@code accumulation_dry_run_trade} under the run's {@code variant}: buys, repayments on a
 *     sell signal, and take profits (a {@code SELL} with cycle 0 and the reason {@code take profit +N%}). There
 *     {@code btc} means coins of this symbol, {@code core_btc_after} holds the core (HODL) coins and {@code cash_after}
 *     minus the loan.</li>
 * </ul>
 * Not thread-safe: called by the candle collection thread only.
 */
public class OverlayDryRunService implements ClosedCandleListener {

    private static final Logger log = LoggerFactory.getLogger(OverlayDryRunService.class);
    private static final int JOURNAL_SIZE = 500;

    /** {@code liquidationWarningPct}: a warning once the price is less than this % above the liquidation price. */
    public record Settings(Symbol symbol, Side buy, Side sell, OverlayLedger.Settings ledger, Duration maxSignalDelay,
                           double liquidationWarningPct, String variant) {}

    /**
     * A buy, a repayment on a sell signal, or a take profit ({@code signal} null). {@code price} is real for all.
     */
    public record Action(boolean buy, boolean takeProfit, Instant time, double price, AccumulationRule.Signal signal,
                         OverlayLedger.Fill fill) {}

    private final Settings settings;
    private final OverlayLedgerStore store;
    private final AccumulationTradeRepository trades;
    private final NotificationPublisher publisher;
    private final Clock clock;
    private final DryRunSignals signals;
    private final Deque<Action> journal = new ArrayDeque<>();
    private OverlayLedger ledger;
    private boolean live;
    private String how;
    private boolean warned;

    public OverlayDryRunService(Settings settings, OverlayLedgerStore store, AccumulationTradeRepository trades,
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

    /** The latest actions, oldest first — for tests and a future status command. */
    public List<Action> journal() {
        return List.copyOf(journal);
    }

    /** Empty until the core is bought (a fresh account without a price yet). */
    public Optional<OverlayLedger> ledger() {
        return Optional.ofNullable(ledger);
    }

    private void goLive(String how) {
        live = true;
        this.how = how;
        Optional<OverlayLedger.State> saved = store.load();
        if (saved.isPresent()) {
            ledger = new OverlayLedger(settings.ledger(), saved.get());
            publisher.send(OverlayDryRunMessages.started(settings, ledger,
                    Double.isNaN(signals.lastPrice()) ? saved.get().startPrice() : signals.lastPrice(), false, how,
                    signals.buyCycle(), signals.sellCycle()));
        } else if (!Double.isNaN(signals.lastPrice())) {
            open(signals.lastPrice());
        }
        // otherwise the core is bought at the first live entry close
    }

    private void open(double price) {
        OverlayLedger.State state = OverlayLedger.State.start(settings.ledger().startCapital(), price, clock.instant());
        store.save(state);
        ledger = new OverlayLedger(settings.ledger(), state);
        publisher.send(OverlayDryRunMessages.started(settings, ledger, price, true, how, signals.buyCycle(), signals.sellCycle()));
    }

    private void account(Instant closeTime, AccumulationRule.Bar bar) {
        if (ledger == null) {
            open(bar.close());
            return;
        }
        if (ledger.state().liquidated()) {
            return;
        }
        boolean changed = false;
        if (!bar.openTime().isBefore(ledger.state().lastChangeAt())) {
            Optional<OverlayLedger.Fill> tp = ledger.takeProfitIfReached(bar.high(), closeTime);
            if (tp.isPresent()) {
                changed = true;
                done(new Action(false, true, closeTime, tp.get().price(), null, tp.get()));
            }
        }
        changed |= ledger.accrueFunding(settings.buy().entry().duration()) > 0;
        Optional<OverlayLedger.Snapshot> liquidated = ledger.liquidateIfBelow(bar.low(), closeTime);
        if (liquidated.isPresent()) {
            store.save(ledger.state());
            publisher.send(OverlayDryRunMessages.liquidated(settings, liquidated.get(), ledger.state()));
            return;
        }
        if (changed) {
            store.save(ledger.state());
        }
        double liq = ledger.liquidationPrice();
        double distance = liq > 0 ? (bar.close() - liq) / bar.close() * 100 : Double.POSITIVE_INFINITY;
        if (!warned && distance < settings.liquidationWarningPct()) {
            warned = true;
            publisher.send(OverlayDryRunMessages.liquidationWarning(settings, ledger.snapshot(bar.close()), distance));
        } else if (warned && distance > settings.liquidationWarningPct() + 5) {
            warned = false;   // a new warning only after the distance grew back by 5 points
        }
    }

    private void act(boolean buy, AccumulationRule.Signal signal, Instant closeTime) {
        Duration late = Duration.between(closeTime, clock.instant());
        double price = buy ? signal.price() : 1 / signal.price();
        if (late.compareTo(settings.maxSignalDelay()) > 0) {
            log.info("Nakładka na sucho {}: {} {} z {} pominięta — świeca zamknięta {} temu", settings.variant(),
                    buy ? "zakup" : "spłata", price, signal.time(), late);
            return;
        }
        if (ledger == null) {
            log.info("Nakładka na sucho {}: {} z {} pominięta — rdzeń jeszcze nie kupiony", settings.variant(),
                    buy ? "zakup" : "spłata", signal.time());
            return;
        }
        OverlayLedger.Fill fill = buy ? ledger.buy(price, signal.time()) : ledger.repay(price, signal.time());
        if (fill.done()) {
            store.save(ledger.state());
        }
        done(new Action(buy, false, signal.time(), price, signal, fill));
    }

    private void done(Action action) {
        record(action);
        journal.addLast(action);
        if (journal.size() > JOURNAL_SIZE) {
            journal.removeFirst();
        }
        publisher.send(OverlayDryRunMessages.action(settings, action));
    }

    private void announce(Zone zone, Instant closeTime) {
        Duration late = Duration.between(closeTime, clock.instant());
        if (late.compareTo(settings.maxSignalDelay()) > 0 || ledger == null) {
            log.info("Nakładka na sucho {}: {} strefy {} (cykl {}) z {} bez wiadomości", settings.variant(),
                    zone.opened() ? "otwarcie" : "zamknięcie", zone.buy() ? "zakupu" : "sprzedaży", zone.cycle().number(),
                    zone.time());
            return;
        }
        publisher.send(OverlayDryRunMessages.zone(settings, zone, ledger.snapshot(zone.price())));
    }

    private void record(Action a) {
        OverlayLedger.Fill f = a.fill();
        OverlayLedger.Snapshot after = f.after();
        AccumulationRule.Signal sig = a.signal();
        double sign = a.buy() ? 1 : -1;   // a sale's wt1 comes from the mirrored rule
        String reason = !f.done() ? f.reason()
                : a.takeProfit() ? String.format(Locale.ROOT, "take profit +%s%%", trim(settings.ledger().takeProfitPct())) : null;
        AccumulationTrade trade = new AccumulationTrade(null, settings.symbol().code(), settings.variant(),
                a.buy() ? AccumulationTrade.Side.BUY : AccumulationTrade.Side.SELL, a.time(),
                sig == null ? 0 : sig.cycle(), sig == null ? 0 : sig.number(), money(a.price()), f.done(), reason,
                money(f.units()), money(f.usd()),
                sig == null ? 0 : sign * sig.contextWt1(), sig == null ? 0 : sign * sig.windowWt1(),
                sig == null ? 0 : sign * sig.entryWt1(),
                money(after.equity()), money(-after.loan()), money(after.units()), money(after.coreUnits()), after.leverage(),
                clock.instant());
        try {
            trades.save(trade);
        } catch (RuntimeException e) {
            log.error("Nakładka na sucho: nie zapisano historii {} z {}: {}", trade.side(), trade.signalTime(), e.toString(), e);
        }
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.format(Locale.ROOT, "%.0f", v) : String.valueOf(v);
    }

    private static BigDecimal money(double v) {
        return new BigDecimal(v, MathContext.DECIMAL64).setScale(18, RoundingMode.HALF_UP);
    }
}
