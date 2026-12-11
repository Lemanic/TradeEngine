package pl.tradeengine.application.service.accumulation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Action;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Settings;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.accumulation.AccumulationLedgerStore;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Real BTC candles (CRYPTO:BTCUSD M5 from {@code data/btc_m5.csv}, half a year) through the dry run, compared with the
 * backtest simulator on the same candles. {@code data/} is git-ignored — the repository is public and the candles are
 * TradingView exports — so without the file every test here is skipped, not failed.
 */
class AccumulationDryRunServiceTest {

    private static final Path DATA = Path.of("data/btc_m5.csv");
    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant FROM = Instant.parse("2025-06-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2025-12-01T00:00:00Z");
    private static final Instant SPLIT = Instant.parse("2025-08-15T00:00:00Z");
    private static final List<Timeframe> TFS = List.of(Timeframe.M5, Timeframe.M15, Timeframe.H4, Timeframe.D1);
    private static final AccumulationRule.Config BUY = new AccumulationRule.Config(-60, -50, 1, 3);
    private static final AccumulationRule.Config SELL = new AccumulationRule.Config(-40, -40, 1, 3);
    private static final Settings SETTINGS = new Settings(BTC,
            new Side(Timeframe.H4, Timeframe.M15, Timeframe.M5, BUY),
            new Side(Timeframe.D1, Timeframe.M15, Timeframe.M5, SELL),
            new AccumulationLedger.Settings(1000, 0.20, 2.0, 0.50), Duration.ofMinutes(15));

    private static Map<Timeframe, List<Candle>> candles;

    private final FakeNotificationPublisher publisher = new FakeNotificationPublisher();
    private final InMemoryStore store = new InMemoryStore();
    private final InMemoryTrades trades = new InMemoryTrades();
    private final MutableClock clock = new MutableClock(FROM);
    private AccumulationDryRunService service;

    @BeforeAll
    static void loadCandles() throws Exception {
        if (!Files.exists(DATA)) {
            return;
        }
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(DATA, BTC, Timeframe.M5).stream()
                .filter(c -> !c.openTime().toInstant().isBefore(FROM) && c.openTime().toInstant().isBefore(TO)).toList();
        candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5.stream().map(AccumulationDryRunServiceTest::candle).toList());
        for (Timeframe tf : List.of(Timeframe.M15, Timeframe.H4, Timeframe.D1)) {
            candles.put(tf, CandleResampler.resample(m5, tf).stream().map(AccumulationDryRunServiceTest::candle).toList());
        }
    }

    @BeforeEach
    void setUp() {
        assumeTrue(candles != null, "data/btc_m5.csv is not here (git-ignored) — skipping the real-candle dry run tests");
        service = new AccumulationDryRunService(SETTINGS, store, trades, publisher, clock);
    }

    @Test
    void liveSignalsAfterAWarmUpAreExactlyTheBacktestsSignals() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        List<Instant> buys = service.journal().stream().filter(Action::buy).map(Action::time).toList();
        List<Instant> sells = service.journal().stream().filter(a -> !a.buy()).map(Action::time).toList();
        assertThat(buys).isNotEmpty().isEqualTo(backtestSignals(false, SPLIT));
        assertThat(sells).isNotEmpty().isEqualTo(backtestSignals(true, SPLIT));
    }

    @Test
    void aWarmUpEndingInsideABuyCycleContinuesThatCycle() {
        // Cut between the first and second buy of a cycle: the second buy needs the cycle, its window and the 1%
        // rule against the first — none of which a dry run without the replayed state would have.
        Instant split = insideACycle(false);
        warmUpUntil(split);
        playLiveFrom(split, Duration.ofSeconds(10));

        assertThat(service.journal().stream().filter(Action::buy).map(Action::time).toList())
                .isEqualTo(backtestSignals(false, split));
    }

    @Test
    void aWarmUpEndingInsideASellCycleContinuesThatCycle() {
        Instant split = insideACycle(true);
        warmUpUntil(split);
        playLiveFrom(split, Duration.ofSeconds(10));

        assertThat(service.journal().stream().filter(a -> !a.buy()).map(Action::time).toList())
                .isEqualTo(backtestSignals(true, split));
    }

    @Test
    void theWarmUpEmitsNothingButTheStartMessage() {
        warmUpUntil(SPLIT);

        assertThat(service.journal()).isEmpty();
        assertThat(publisher.sent()).singleElement().asString()
                .contains("Akumulacja na sucho").contains("nowe konto wirtualne").contains("zakup 20%");
        assertThat(store.saved).isPresent();
    }

    @Test
    void everyActionGoesToTelegramWithTheAccountAfterIt() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        assertThat(publisher.sent()).hasSize(service.journal().size() + 1);
        assertThat(publisher.sent()).anyMatch(m -> m.contains("KUP (na sucho)") && m.contains("20% kapitału")
                && m.contains("konto: kapitał"));
        assertThat(publisher.sent()).anyMatch(m -> m.contains("SPRZEDAJ (na sucho)"));
    }

    @Test
    void theAccountIsSavedAfterEveryTradeAndResumedAfterARestart() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));
        AccumulationLedger.State afterRun = store.saved.orElseThrow();
        assertThat(afterRun.buys()).isPositive();

        FakeNotificationPublisher next = new FakeNotificationPublisher();
        AccumulationDryRunService restarted = new AccumulationDryRunService(SETTINGS, store, trades, next, clock);
        for (Timeframe tf : TFS) {
            restarted.warmUp(BTC, tf, candles.get(tf));
        }

        assertThat(restarted.ledger().orElseThrow().state()).isEqualTo(afterRun);
        assertThat(next.sent()).singleElement().asString().contains("wznowione");
    }

    @Test
    void everySignalIsKeptAsHistoryWithTheAccountAfterIt() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        assertThat(trades.saved).hasSameSizeAs(service.journal());
        AccumulationLedger.State end = store.saved.orElseThrow();
        assertThat(trades.saved.stream().filter(t -> t.side() == AccumulationTrade.Side.BUY && t.executed())).hasSize(end.buys());
        assertThat(trades.saved.stream().filter(t -> t.side() == AccumulationTrade.Side.SELL && t.executed())).hasSize(end.sells());
        assertThat(trades.saved).allSatisfy(t -> {
            assertThat(t.symbol()).isEqualTo("BTCUSD");
            if (t.executed()) {
                assertThat(t.skipReason()).isNull();
            } else {
                assertThat(t.skipReason()).isNotBlank();
            }
        });
        // A sale carries the real sign of wt1 (positive, above the +40 level), not the mirrored one.
        assertThat(trades.saved.stream().filter(t -> t.side() == AccumulationTrade.Side.SELL))
                .allSatisfy(t -> assertThat(t.contextWt1()).isGreaterThan(40));
        AccumulationTrade last = trades.saved.getLast();
        assertThat(last.btcAfter().doubleValue()).isCloseTo(end.btc(), within(1e-12));
    }

    @Test
    void aFailingHistoryWriteNeverStopsTheRun() {
        AccumulationDryRunService flaky = new AccumulationDryRunService(SETTINGS, store, new AccumulationTradeRepository() {
            @Override
            public AccumulationTrade save(AccumulationTrade trade) {
                throw new IllegalStateException("database down");
            }

            @Override
            public List<AccumulationTrade> findBySymbol(String symbol) {
                return List.of();
            }
        }, publisher, clock);
        service = flaky;
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        assertThat(flaky.journal()).isNotEmpty();
        assertThat(store.saved.orElseThrow().buys()).isPositive();
    }

    @Test
    void aSignalFromACandleClosedLongAgoIsNotActedOn() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofHours(1));   // as if every candle were a gap filled an hour late

        assertThat(service.journal()).isEmpty();
        assertThat(store.saved.orElseThrow().buys()).isZero();
    }

    @Test
    void candlesOfOtherMarketsAndTimeframesAreIgnored() {
        warmUpUntil(SPLIT);
        Candle last = candles.get(Timeframe.M5).getLast();

        service.onClosed(new Candle(new Symbol("ETHUSD"), Timeframe.M5, last.openTime(), last.open(), last.high(),
                last.low(), last.close(), last.volume()));
        service.onClosed(new Candle(BTC, Timeframe.H1, last.openTime(), last.open(), last.high(), last.low(),
                last.close(), last.volume()));

        assertThat(service.journal()).isEmpty();
        assertThat(publisher.sent()).hasSize(1);
    }

    // ── fixtures ──

    private void warmUpUntil(Instant until) {
        for (Timeframe tf : TFS) {
            service.warmUp(BTC, tf, candles.get(tf).stream().filter(c -> !c.closeTime().isAfter(until)).toList());
        }
    }

    /** Every candle closing after {@code from}, in collection order (M5 first at the same instant), {@code late} after its close. */
    private void playLiveFrom(Instant from, Duration late) {
        List<Candle> live = new ArrayList<>();
        TFS.forEach(tf -> candles.get(tf).stream().filter(c -> c.closeTime().isAfter(from)).forEach(live::add));
        live.sort(Comparator.comparing(Candle::closeTime).thenComparing(c -> c.timeframe().getDuration()));
        for (Candle c : live) {
            clock.now = c.closeTime().plus(late);
            service.onClosed(c);
        }
    }

    /** Halfway between the first and the second signal of the first cycle with two, after a month of history. */
    private static Instant insideACycle(boolean sell) {
        MomentumAccumulationSimulator.Cycle cycle = backtest(sell).cycles().stream()
                .filter(c -> c.buys().size() >= 2 && c.buys().getFirst().time().toInstant().isAfter(FROM.plus(Duration.ofDays(30))))
                .findFirst().orElseThrow();
        Instant first = cycle.buys().get(0).time().toInstant();
        Instant second = cycle.buys().get(1).time().toInstant();
        return first.plus(Duration.between(first, second).dividedBy(2));
    }

    /** The same rule through the backtest simulator over the whole half-year; signals after {@code split}. */
    private static List<Instant> backtestSignals(boolean sell, Instant split) {
        return backtest(sell).buys().stream().map(b -> b.time().toInstant()).filter(t -> t.isAfter(split)).toList();
    }

    private static MomentumAccumulationSimulator.Result backtest(boolean sell) {
        Map<Timeframe, List<Bar>> bars = new EnumMap<>(Timeframe.class);
        for (Timeframe tf : TFS) {
            WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
            List<Bar> list = new ArrayList<>();
            for (Candle c : candles.get(tf)) {
                WaveTrendIndicator.WaveTrendResult w = wt.next(AccumulationDryRunService.hlc3(c));
                list.add(new Bar(utc(c.openTime()), utc(c.closeTime()), c.high().doubleValue(), c.low().doubleValue(),
                        c.close().doubleValue(), w.wt1(), w.wt2(), w.crossUp(), w.crossDown()));
            }
            bars.put(tf, list);
        }
        AccumulationRule.Config c = sell ? SELL : BUY;
        MomentumAccumulationSimulator sim = new MomentumAccumulationSimulator(new MomentumAccumulationSimulator.Config(
                c.contextBelow(), c.windowBelow(), c.minDropPct(), c.contextBarsAfterTrough()));
        return sell
                ? sim.run(SignalMirror.bars(bars.get(Timeframe.M5)), SignalMirror.bars(bars.get(Timeframe.M15)),
                SignalMirror.bars(bars.get(Timeframe.D1)))
                : sim.run(bars.get(Timeframe.M5), bars.get(Timeframe.M15), bars.get(Timeframe.H4));
    }

    private static Candle candle(PriceCandle p) {
        return new Candle(BTC, p.timeframe(), p.openTime().toInstant(), p.open(), p.high(), p.low(), p.close(), BigDecimal.ZERO);
    }

    private static ZonedDateTime utc(Instant t) {
        return t.atZone(ZoneOffset.UTC);
    }

    private static final class InMemoryStore implements AccumulationLedgerStore {
        Optional<AccumulationLedger.State> saved = Optional.empty();

        @Override
        public Optional<AccumulationLedger.State> load() {
            return saved;
        }

        @Override
        public void save(AccumulationLedger.State state) {
            saved = Optional.of(state);
        }
    }

    private static final class InMemoryTrades implements AccumulationTradeRepository {
        final List<AccumulationTrade> saved = new ArrayList<>();

        @Override
        public AccumulationTrade save(AccumulationTrade trade) {
            AccumulationTrade stored = trade.withId((long) saved.size() + 1);
            saved.add(stored);
            return stored;
        }

        @Override
        public List<AccumulationTrade> findBySymbol(String symbol) {
            return saved.stream().filter(t -> t.symbol().equals(symbol)).toList();
        }
    }

    private static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
