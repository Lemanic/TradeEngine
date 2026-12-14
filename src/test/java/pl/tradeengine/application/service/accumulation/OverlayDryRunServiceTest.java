package pl.tradeengine.application.service.accumulation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.adapter.outbound.file.JsonFileOverlayLedgerStore;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.application.service.accumulation.OverlayDryRunService.Action;
import pl.tradeengine.application.service.accumulation.OverlayDryRunService.Settings;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.accumulation.OverlayLedger;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;
import pl.tradeengine.domain.port.accumulation.OverlayLedgerStore;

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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The third dry run: TAO as HODL plus an overlay, buy H8 &gt; M10 &gt; M5 −60/−50, sell D2 &gt; M10 &gt; M5 +30/+40,
 * TP +5%. Real TAO candles ({@code data/tao_m5.csv}, nine months) — skipped, not failed, where the git-ignored file is
 * missing. The signals must be the backtest's, the account the arithmetic of {@code OverlayBacktest} replayed on M5.
 */
class OverlayDryRunServiceTest {

    private static final Path DATA = Path.of("data/tao_m5.csv");
    private static final Symbol TAO = new Symbol("TAOBUSD");
    private static final Instant FROM = Instant.parse("2025-03-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2025-12-01T00:00:00Z");
    private static final Instant SPLIT = Instant.parse("2025-06-01T00:00:00Z");
    private static final Instant RESTART = Instant.parse("2025-09-10T13:25:00Z");
    private static final List<Timeframe> COLLECTED = List.of(Timeframe.M5, Timeframe.H8, Timeframe.D2);
    private static final DryRunInterval M10 = DryRunInterval.parse("M10");
    private static final AccumulationRule.Config BUY = new AccumulationRule.Config(-60, -50, 1, 3);
    private static final AccumulationRule.Config SELL = new AccumulationRule.Config(-30, -40, 1, 3);
    private static final OverlayLedger.Settings PLAN = new OverlayLedger.Settings(1000, 1.25, 0.25, 5, 0.1095, 0.10, 10);
    private static final Settings SETTINGS = new Settings(TAO,
            new Side(DryRunInterval.of(Timeframe.H8), M10, DryRunInterval.of(Timeframe.M5), BUY),
            new Side(DryRunInterval.of(Timeframe.D2), M10, DryRunInterval.of(Timeframe.M5), SELL),
            PLAN, Duration.ofMinutes(15), 20, "TAO");

    private static Map<Timeframe, List<Candle>> candles;

    @TempDir
    Path dir;

    private final FakeNotificationPublisher publisher = new FakeNotificationPublisher();
    private final List<AccumulationTrade> history = new ArrayList<>();
    private final MutableClock clock = new MutableClock(FROM);
    private OverlayLedgerStore store;

    @BeforeAll
    static void loadCandles() throws Exception {
        if (!Files.exists(DATA)) {
            return;
        }
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(DATA, TAO, Timeframe.M5).stream()
                .filter(c -> !c.openTime().toInstant().isBefore(FROM) && c.openTime().toInstant().isBefore(TO)).toList();
        candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5.stream().map(OverlayDryRunServiceTest::candle).toList());
        for (Timeframe tf : List.of(Timeframe.H8, Timeframe.D2)) {
            candles.put(tf, CandleResampler.resample(m5, tf).stream().map(OverlayDryRunServiceTest::candle).toList());
        }
    }

    @BeforeEach
    void setUp() {
        assumeTrue(candles != null, "data/tao_m5.csv is not here (git-ignored) — skipping the real-candle overlay tests");
        store = new JsonFileOverlayLedgerStore(dir.resolve("tao.json"));
    }

    @Test
    void liveSignalsAreExactlyTheBacktestsSignals() {
        OverlayDryRunService service = service();
        warmUpUntil(service, SPLIT);
        playLive(service, SPLIT, TO);

        List<Instant> buys = service.journal().stream().filter(Action::buy).map(Action::time).toList();
        List<Instant> sells = service.journal().stream().filter(a -> !a.buy() && !a.takeProfit()).map(Action::time).toList();
        assertThat(buys).isNotEmpty().isEqualTo(backtestSignals(false));
        assertThat(sells).isNotEmpty().isEqualTo(backtestSignals(true));
    }

    @Test
    void theAccountIsTheBacktestsArithmeticReplayedOnM5() {
        OverlayDryRunService service = service();
        warmUpUntil(service, SPLIT);
        playLive(service, SPLIT, TO);

        Replay expected = replay();
        OverlayLedger.State st = service.ledger().orElseThrow().state();
        assertThat(st.startPrice()).isEqualTo(expected.start);
        assertThat(st.units()).isCloseTo(expected.units, within(1e-9 * expected.units));
        assertThat(st.loan()).isCloseTo(expected.loan, within(1e-6));
        assertThat(st.takeProfits()).isEqualTo(expected.takeProfits).isPositive();
        assertThat(st.buys()).isEqualTo(expected.buys);
        assertThat(st.liquidated()).isFalse();
    }

    @Test
    void aRestartContinuesTheSameAccountFromItsFile() {
        OverlayDryRunService once = service();
        warmUpUntil(once, SPLIT);
        playLive(once, SPLIT, TO);
        OverlayLedger.State whole = once.ledger().orElseThrow().state();

        Path file = dir.resolve("restarted.json");
        store = new JsonFileOverlayLedgerStore(file);
        OverlayDryRunService first = service();
        warmUpUntil(first, SPLIT);
        playLive(first, SPLIT, RESTART);
        store = new JsonFileOverlayLedgerStore(file);
        OverlayDryRunService second = service();
        warmUpUntil(second, RESTART);
        playLive(second, RESTART, TO);

        assertThat(second.ledger().orElseThrow().state()).isEqualTo(whole);
        assertThat(publisher.sent()).filteredOn(m -> m.contains("HODL + nakładka na sucho")).last().asString().contains("wznowione");
    }

    @Test
    void historyRowsCarryTheVariantTheCoreAndTheTakeProfits() {
        OverlayDryRunService service = service();
        warmUpUntil(service, SPLIT);
        playLive(service, SPLIT, TO);

        double core = 1000 / service.ledger().orElseThrow().state().startPrice();
        assertThat(history).isNotEmpty().allSatisfy(t -> {
            assertThat(t.variant()).isEqualTo("TAO");
            assertThat(t.symbol()).isEqualTo("TAOBUSD");
            assertThat(t.coreBtcAfter().doubleValue()).isCloseTo(core, within(1e-9));
        });
        assertThat(history).filteredOn(t -> "take profit +5%".equals(t.skipReason())).isNotEmpty().allSatisfy(t -> {
            assertThat(t.executed()).isTrue();
            assertThat(t.side()).isEqualTo(AccumulationTrade.Side.SELL);
            assertThat(t.cycle()).isZero();
        });
        assertThat(publisher.sent()).anySatisfy(m -> assertThat(m).startsWith("🎯 TAOBUSD · TP nakładki (na sucho)"));
    }

    @Test
    void withoutAWarmUpTheCoreIsBoughtAtTheFirstLiveClose() {
        OverlayDryRunService service = service();
        playLive(service, SPLIT, SPLIT.plus(Duration.ofHours(1)));

        Candle first = candles.get(Timeframe.M5).stream().filter(c -> c.closeTime().isAfter(SPLIT)).findFirst().orElseThrow();
        assertThat(service.ledger().orElseThrow().state().startPrice()).isEqualTo(first.close().doubleValue());
        assertThat(publisher.sent()).first().asString().contains("nowe konto wirtualne (bez pełnej rozgrzewki)")
                .contains("000,00 USD kupione po");
    }

    @Test
    void theStartMessageTellsTheRulesAndTheCore() {
        OverlayDryRunService service = service();
        warmUpUntil(service, SPLIT);

        assertThat(publisher.sent()).singleElement().asString()
                .startsWith("🧪 HODL + nakładka na sucho · TAOBUSD · nowe konto wirtualne (po rozgrzewce)")
                .contains("do 1,25x").contains("TP +5,0%").contains("kupno H8>M10>M5, sprzedaż D2>M10>M5")
                .contains("konto/HODL 1,000");
    }

    private OverlayDryRunService service() {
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
        return new OverlayDryRunService(SETTINGS, store, trades, publisher, clock);
    }

    private void warmUpUntil(OverlayDryRunService service, Instant until) {
        clock.now = until;
        for (Timeframe tf : COLLECTED) {
            service.warmUp(TAO, tf, candles.get(tf).stream().filter(c -> !c.closeTime().isAfter(until)).toList());
        }
    }

    /** The collected candles closing in (from, to], M5 first at one instant, 10 s after their close. */
    private void playLive(OverlayDryRunService service, Instant from, Instant to) {
        List<Candle> live = new ArrayList<>();
        COLLECTED.forEach(tf -> candles.get(tf).stream().filter(c -> c.closeTime().isAfter(from) && !c.closeTime().isAfter(to))
                .forEach(live::add));
        live.sort(Comparator.comparing(Candle::closeTime).thenComparing(c -> c.timeframe().getDuration()));
        for (Candle c : live) {
            clock.now = c.closeTime().plusSeconds(10);
            service.onClosed(c);
        }
    }

    private record Replay(double start, double units, double loan, int buys, int takeProfits) {}

    /**
     * {@code OverlayBacktest.run} in plain doubles, walked on M5 instead of H1: per candle the take profit (candles
     * opening at or after the last buy), funding, liquidation, then the signals at its close — sale first.
     */
    private static Replay replay() {
        Map<Instant, List<double[]>> alerts = new HashMap<>();   // {buy ? 1 : 0, price}
        for (boolean sell : new boolean[]{false, true}) {
            for (var s : backtestRun(sell)) {
                if (s.time().toInstant().isAfter(SPLIT)) {
                    alerts.computeIfAbsent(s.time().toInstant(), k -> new ArrayList<>())
                            .add(new double[]{sell ? 0 : 1, sell ? 1 / s.price() : s.price()});
                }
            }
        }
        alerts.values().forEach(l -> l.sort(Comparator.comparingDouble(a -> a[0])));
        List<Candle> m5 = candles.get(Timeframe.M5);
        double start = m5.stream().filter(c -> !c.closeTime().isAfter(SPLIT)).reduce((a, b) -> b).orElseThrow().close().doubleValue();
        double units = 1000 / start;
        double loan = 0;
        double ou = 0;
        double oc = 0;
        int buys = 0;
        int tps = 0;
        Instant changed = SPLIT;
        int seen = 0;
        for (Candle c : m5) {
            if (!c.closeTime().isAfter(SPLIT)) {
                continue;
            }
            double high = c.high().doubleValue();
            double low = c.low().doubleValue();
            if (!c.openTime().isBefore(changed) && loan > 0 && ou > 0 && high >= oc / ou * 1.05) {
                double tp = oc / ou * 1.05;
                units -= loan / tp;
                loan = 0;
                ou = 0;
                oc = 0;
                tps++;
                changed = c.closeTime();
            }
            loan += loan * 0.1095 * 300 / (365.0 * 86_400);
            assertThat(loan > 0 && low <= loan / (units * 0.9)).as("no liquidation on this stretch").isFalse();
            for (double[] a : alerts.getOrDefault(c.closeTime(), List.of())) {
                seen++;
                double p = a[1];
                double equity = units * p - loan;
                if (a[0] == 1) {
                    double add = Math.min(0.25 * equity, 1.25 * equity - units * p);
                    if (add >= 10) {
                        units += add / p;
                        ou += add / p;
                        oc += add;
                        loan += add;
                        buys++;
                        changed = c.closeTime();
                    }
                } else if (loan > 1e-9) {
                    units -= loan / p;
                    loan = 0;
                    ou = 0;
                    oc = 0;
                    changed = c.closeTime();
                }
            }
        }
        assertThat(seen).as("every signal lands on an M5 close").isEqualTo(alerts.values().stream().mapToInt(List::size).sum());
        return new Replay(start, units, loan, buys, tps);
    }

    private static List<Instant> backtestSignals(boolean sell) {
        return backtestRun(sell).stream().map(b -> b.time().toInstant()).filter(t -> t.isAfter(SPLIT)).toList();
    }

    private static List<MomentumAccumulationSimulator.Buy> backtestRun(boolean sell) {
        List<Bar> m5 = bars(candles.get(Timeframe.M5));
        List<Bar> m10 = m10(candles.get(Timeframe.M5));
        AccumulationRule.Config c = sell ? SELL : BUY;
        MomentumAccumulationSimulator sim = new MomentumAccumulationSimulator(new MomentumAccumulationSimulator.Config(
                c.contextBelow(), c.windowBelow(), c.minDropPct(), c.contextBarsAfterTrough()));
        var result = sell
                ? sim.run(SignalMirror.bars(m5), SignalMirror.bars(m10), SignalMirror.bars(bars(candles.get(Timeframe.D2))))
                : sim.run(m5, m10, bars(candles.get(Timeframe.H8)));
        return result.buys();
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
        return new Candle(TAO, p.timeframe(), p.openTime().toInstant(), p.open(), p.high(), p.low(), p.close(), BigDecimal.ZERO);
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
