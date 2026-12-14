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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The second dry run, H8 &gt; M10 &gt; M5 / H12 &gt; M10 &gt; M5: M10 is not collected, the dry run builds it from M5.
 * Real BTC candles ({@code data/btc_m5.csv}, half a year) against the backtest simulator with M10 grouped here —
 * skipped, not failed, where the git-ignored file is missing.
 */
class AccumulationDryRunH8ServiceTest {

    private static final Path DATA = Path.of("data/btc_m5.csv");
    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant FROM = Instant.parse("2025-06-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2025-12-01T00:00:00Z");
    private static final Instant SPLIT = Instant.parse("2025-08-15T00:00:00Z");
    private static final List<Timeframe> COLLECTED = List.of(Timeframe.M5, Timeframe.H8, Timeframe.H12);
    private static final DryRunInterval M10 = DryRunInterval.parse("M10");
    private static final AccumulationRule.Config BUY = new AccumulationRule.Config(-50, -50, 1, 3);
    private static final AccumulationRule.Config SELL = new AccumulationRule.Config(-50, -40, 1, 3);
    private static final Settings SETTINGS = new Settings(BTC,
            new Side(DryRunInterval.of(Timeframe.H8), M10, DryRunInterval.of(Timeframe.M5), BUY),
            new Side(DryRunInterval.of(Timeframe.H12), M10, DryRunInterval.of(Timeframe.M5), SELL),
            new AccumulationLedger.Settings(500, 80_000, 80_000, 0.5, 2.0, 0, 2.5, 0.1095, 30, 0.0125, 10, List.of(),
                    AccumulationLedger.SellMode.REPAY_LOAN),
            Duration.ofMinutes(15), 20, "H8");

    private static Map<Timeframe, List<Candle>> candles;

    private final FakeNotificationPublisher publisher = new FakeNotificationPublisher();
    private final List<AccumulationTrade> history = new ArrayList<>();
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
        candles.put(Timeframe.M5, m5.stream().map(AccumulationDryRunH8ServiceTest::candle).toList());
        for (Timeframe tf : List.of(Timeframe.H8, Timeframe.H12)) {
            candles.put(tf, CandleResampler.resample(m5, tf).stream().map(AccumulationDryRunH8ServiceTest::candle).toList());
        }
    }

    @BeforeEach
    void setUp() {
        assumeTrue(candles != null, "data/btc_m5.csv is not here (git-ignored) — skipping the real-candle dry run tests");
        AccumulationLedgerStore store = new AccumulationLedgerStore() {
            private AccumulationLedger.State state;

            @Override
            public Optional<AccumulationLedger.State> load() {
                return Optional.ofNullable(state);
            }

            @Override
            public void save(AccumulationLedger.State s) {
                state = s;
            }
        };
        AccumulationTradeRepository trades = new AccumulationTradeRepository() {
            @Override
            public AccumulationTrade save(AccumulationTrade trade) {
                history.add(trade);
                return trade;
            }

            @Override
            public List<AccumulationTrade> findBySymbol(String symbol) {
                return List.copyOf(history);
            }
        };
        service = new AccumulationDryRunService(SETTINGS, store, trades, publisher, clock);
    }

    @Test
    void liveSignalsWithM10BuiltFromM5AreExactlyTheBacktestsSignals() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT);

        List<Instant> buys = service.journal().stream().filter(Action::buy).map(Action::time).toList();
        List<Instant> sells = service.journal().stream().filter(a -> !a.buy()).map(Action::time).toList();
        assertThat(buys).isNotEmpty().isEqualTo(backtestSignals(false));
        assertThat(sells).isNotEmpty().isEqualTo(backtestSignals(true));
    }

    @Test
    void theWarmUpOfM5AloneWarmsUpM10Too() {
        warmUpUntil(SPLIT);

        assertThat(publisher.sent()).singleElement().asString().contains("(po rozgrzewce)").contains("kupno H8>M10>M5, sprzedaż H12>M10>M5");
    }

    @Test
    void historyRowsCarryTheVariant() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT);

        assertThat(history).isNotEmpty().allSatisfy(t -> assertThat(t.variant()).isEqualTo("H8"));
    }

    private void warmUpUntil(Instant until) {
        for (Timeframe tf : COLLECTED) {
            service.warmUp(BTC, tf, candles.get(tf).stream().filter(c -> !c.closeTime().isAfter(until)).toList());
        }
    }

    /** The collected candles closing after {@code from}, M5 first at one instant, 10 s after their close. */
    private void playLiveFrom(Instant from) {
        List<Candle> live = new ArrayList<>();
        COLLECTED.forEach(tf -> candles.get(tf).stream().filter(c -> c.closeTime().isAfter(from)).forEach(live::add));
        live.sort(Comparator.comparing(Candle::closeTime).thenComparing(c -> c.timeframe().getDuration()));
        for (Candle c : live) {
            clock.now = c.closeTime().plusSeconds(10);
            service.onClosed(c);
        }
    }

    private static List<Instant> backtestSignals(boolean sell) {
        List<Bar> m5 = bars(candles.get(Timeframe.M5));
        List<Bar> m10 = m10(candles.get(Timeframe.M5));
        AccumulationRule.Config c = sell ? SELL : BUY;
        MomentumAccumulationSimulator sim = new MomentumAccumulationSimulator(new MomentumAccumulationSimulator.Config(
                c.contextBelow(), c.windowBelow(), c.minDropPct(), c.contextBarsAfterTrough()));
        var result = sell
                ? sim.run(SignalMirror.bars(m5), SignalMirror.bars(m10), SignalMirror.bars(bars(candles.get(Timeframe.H12))))
                : sim.run(m5, m10, bars(candles.get(Timeframe.H8)));
        return result.buys().stream().map(b -> b.time().toInstant()).filter(t -> t.isAfter(SPLIT)).toList();
    }

    /** M10 the plain way: both M5 candles of every 10-minute bucket of the epoch, WaveTrend on their hlc3. */
    private static List<Bar> m10(List<Candle> m5) {
        Map<Long, List<Candle>> buckets = new LinkedHashMap<>();
        long size = Duration.ofMinutes(10).toMillis();
        for (Candle c : m5) {
            buckets.computeIfAbsent(Math.floorDiv(c.openTime().toEpochMilli(), size), k -> new ArrayList<>()).add(c);
        }
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        List<Bar> out = new ArrayList<>();
        buckets.forEach((k, list) -> {
            if (list.size() != 2) {
                return;
            }
            BigDecimal high = list.get(0).high().max(list.get(1).high());
            BigDecimal low = list.get(0).low().min(list.get(1).low());
            BigDecimal close = list.get(1).close();
            WaveTrendIndicator.WaveTrendResult w = wt.next(high.add(low).add(close).divide(BigDecimal.valueOf(3), java.math.MathContext.DECIMAL64));
            out.add(new Bar(list.get(0).openTime().atZone(ZoneOffset.UTC), list.get(1).closeTime().atZone(ZoneOffset.UTC),
                    high.doubleValue(), low.doubleValue(), close.doubleValue(), w.wt1(), w.wt2(), w.crossUp(), w.crossDown()));
        });
        return out;
    }

    private static List<Bar> bars(List<Candle> list) {
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        List<Bar> out = new ArrayList<>();
        for (Candle c : list) {
            WaveTrendIndicator.WaveTrendResult w = wt.next(AccumulationDryRunService.hlc3(c));
            out.add(new Bar(c.openTime().atZone(ZoneOffset.UTC), c.closeTime().atZone(ZoneOffset.UTC), c.high().doubleValue(),
                    c.low().doubleValue(), c.close().doubleValue(), w.wt1(), w.wt2(), w.crossUp(), w.crossDown()));
        }
        return out;
    }

    private static Candle candle(PriceCandle p) {
        return new Candle(BTC, p.timeframe(), p.openTime().toInstant(), p.open(), p.high(), p.low(), p.close(), BigDecimal.ZERO);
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
