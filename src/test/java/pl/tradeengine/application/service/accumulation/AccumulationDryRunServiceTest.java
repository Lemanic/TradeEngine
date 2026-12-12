package pl.tradeengine.application.service.accumulation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Action;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Settings;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Zone;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final java.util.Locale PL = java.util.Locale.forLanguageTag("pl-PL");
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
            ledger(80_000, 0.5, 2.0, List.of(new AccumulationLedger.TopUp(105_000, 500))), Duration.ofMinutes(15), 20);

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
                .contains("Akumulacja na sucho").contains("nowe konto wirtualne")
                .contains("strefa zakupów do " + usd(80_000) + ", przetrwanie " + usd(80_000)
                        + " (strata przy nim maks. 50,0% wpłat), baza 0,0% przy pierwszym zakupie, limit 2,0x, sprzedaż spłaca pożyczkę")
                .contains("dopłaty: 500,00 USD przy " + usd(105_000));
        assertThat(store.saved).isPresent();
    }

    @Test
    void everyActionGoesToTelegramWithTheAccountAfterIt() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        long topUps = publisher.sent().stream().filter(m -> m.startsWith("💰")).count();
        long warnings = publisher.sent().stream().filter(m -> m.startsWith("⚠️")).count();
        assertThat(publisher.sent()).hasSize(1 + service.journal().size() + service.zones().size() + (int) topUps + (int) warnings);
        assertThat(publisher.sent()).anyMatch(m -> m.contains("KUP (na sucho)") && m.contains("kapitału · do końca strefy " + usd(80_000))
                && m.contains("konto: kapitał"));
        assertThat(publisher.sent()).anyMatch(m -> m.contains("SPRZEDAJ (na sucho)"));
    }

    @Test
    void everyTradeMessageShowsItsRealShareTheLeverageAndTheLiquidationPrice() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        List<String> sent = publisher.sent();
        List<Action> done = service.journal().stream().filter(a -> a.fill().done()).toList();
        assertThat(done).anyMatch(Action::buy);
        for (Action a : done) {
            AccumulationLedger.Snapshot after = a.fill().after();
            String head = (a.buy() ? "KUP" : "SPRZEDAJ") + " (na sucho) po " + String.format(PL, "%,.2f", a.price());
            String message = sent.stream().filter(m -> m.contains(head)).findFirst().orElseThrow();
            assertThat(message).as(message).contains(String.format(PL, "lewar %.2fx", after.leverage()));
            if (a.buy()) {
                assertThat(message).contains(String.format(PL, "%.1f%% kapitału", 100 * a.fill().usd() / after.equity()));
                assertThat(message.contains("przycięte do limitu 2,0x")).as(message).isEqualTo(a.fill().capped());
                assertThat(after.leverage()).isLessThanOrEqualTo(2.0 + 1e-9);
            } else {
                // a sale repays the whole loan: no leverage above 1x and nothing left to liquidate
                assertThat(message).contains("spłata całej pożyczki").contains("bez likwidacji");
                assertThat(after.loan()).isZero();
            }
            if (after.liquidationPrice() > 0) {
                assertThat(message).contains(String.format(PL, "likwidacja %,.2f", after.liquidationPrice()));
            }
        }
        assertThat(done).as("some buy in this half-year needs a loan").anyMatch(a -> a.buy() && a.fill().after().loan() > 0);
        assertThat(done).as("and one is cut to the 2x cap").anyMatch(a -> a.fill().capped());
        // the floor budget: buys grow while the price falls towards the floor
        List<Action> buys = done.stream().filter(Action::buy).toList();
        assertThat(buys.getLast().fill().usd() + buys.get(buys.size() - 2).fill().usd())
                .isGreaterThan(buys.get(0).fill().usd() + buys.get(1).fill().usd());
    }

    @Test
    void theFirstBuyCarriesTheBaseAndLaterOnesCountDownToTheEndOfTheZone() {
        // the shape of the prod plan scaled to this half-year: survival 70k, zone down to 90k, base 20%
        Settings zone = new Settings(BTC, SETTINGS.buy(), SETTINGS.sell(), new AccumulationLedger.Settings(500, 70_000,
                90_000, 0.7, 2.0, 0.2, 2.5, 0.1095, 30, 0.0125, 10, List.of(), AccumulationLedger.SellMode.REPAY_LOAN),
                Duration.ofMinutes(15), 20);
        service = new AccumulationDryRunService(zone, store, trades, publisher, clock);
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        List<String> buys = publisher.sent().stream().filter(m -> m.contains("KUP (na sucho)") && m.contains("paczka")).toList();
        assertThat(buys.getFirst()).contains("(w tym baza 100,00 USD)").contains("do końca strefy " + usd(90_000));
        assertThat(buys.subList(1, buys.size())).noneMatch(m -> m.contains("w tym baza"));
        assertThat(publisher.sent().getFirst()).contains("strefa zakupów do " + usd(90_000)).contains("baza 20,0%");
    }

    @Test
    void aPlannedTopUpComesOnceWhenThePriceFirstClosesAtItsLevel() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        assertThat(publisher.sent().stream().filter(m -> m.startsWith("💰"))).singleElement().asString()
                .contains("dopłata (na sucho) 500,00 USD").contains("przelej teraz 500,00 USD na subkonto");
        assertThat(store.saved.orElseThrow().deposited()).isEqualTo(1000);
        assertThat(store.saved.orElseThrow().fundingPaid()).isPositive();
    }

    @Test
    void aVirtualLiquidationIsAnnouncedOnceZeroesTheAccountAndStopsBuying() {
        // a floor the drop of November 2025 goes through, ten times leverage: the account cannot survive it
        Settings reckless = new Settings(BTC, SETTINGS.buy(), SETTINGS.sell(), ledger(100_000, 1.0, 10, List.of()),
                Duration.ofMinutes(15), 20);
        service = new AccumulationDryRunService(reckless, store, trades, publisher, clock);
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        List<String> sent = publisher.sent();
        int warning = indexOf(sent, "⚠️");
        int liquidation = indexOf(sent, "💥");
        assertThat(warning).as("a warning before the liquidation").isBetween(1, liquidation - 1);
        assertThat(sent.stream().filter(m -> m.startsWith("💥"))).singleElement().asString()
                .contains("LIKWIDACJA (na sucho)").contains("konto wyzerowane");
        AccumulationLedger.State end = store.saved.orElseThrow();
        assertThat(end.liquidated()).isTrue();
        assertThat(end.btc()).isZero();
        assertThat(service.journal().stream().filter(a -> a.buy() && a.time().isAfter(liquidationTime(sent))))
                .allSatisfy(a -> assertThat(a.fill().reason()).isEqualTo("konto zlikwidowane"));
    }

    @Test
    void zonesOpenAndCloseExactlyWhereTheBacktestsCyclesStartAndEnd() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        for (boolean buy : List.of(true, false)) {
            List<MomentumAccumulationSimulator.Cycle> cycles = backtest(!buy).cycles();
            List<String> expectedOpened = cycles.stream().filter(c -> c.start().toInstant().isAfter(SPLIT))
                    .map(c -> c.number() + "@" + c.start().toInstant()).toList();
            List<String> expectedClosed = cycles.stream().filter(c -> c.end() != null && c.end().toInstant().isAfter(SPLIT))
                    .map(c -> c.number() + "@" + c.end().toInstant()).toList();

            assertThat(zoneMarks(buy, true)).as(buy ? "buy zones opened" : "sell zones opened").isNotEmpty()
                    .isEqualTo(expectedOpened);
            assertThat(zoneMarks(buy, false)).as(buy ? "buy zones closed" : "sell zones closed").isNotEmpty()
                    .isEqualTo(expectedClosed);
        }
    }

    @Test
    void everyTradeOfAZoneIsAnnouncedBetweenItsOpeningAndItsClosing() {
        // (A buy on the very candle that closes a zone — announced before the closing — does not occur in this
        // half-year, so the order at one instant is not pinned here; it is the order of the calls in onClosed.)
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        List<String> sent = publisher.sent();
        for (Zone z : service.zones()) {
            int zoneAt = indexOf(sent, z);
            service.journal().stream().filter(a -> a.buy() == z.buy() && a.signal().cycle() == z.cycle().number())
                    .forEach(a -> assertThat(sent.indexOf(sent.stream().filter(m -> m.contains(z.buy() ? "KUP" : "SPRZEDAJ")
                            && m.contains("cykl " + a.signal().cycle() + " · " + (a.buy() ? "zakup " : "sprzedaż ")
                            + a.signal().number() + " ")).findFirst().orElseThrow()))
                            .as("trade %s of cycle %d vs zone message", a.time(), z.cycle().number())
                            .satisfies(i -> {
                                if (z.opened()) {
                                    assertThat(i).isGreaterThan(zoneAt);
                                } else {
                                    assertThat(i).isLessThan(zoneAt);
                                }
                            }));
        }
    }

    @Test
    void zoneMessagesNameTheCycleTheLevelsAndTheRealSignOfASellZone() {
        warmUpUntil(SPLIT);
        playLiveFrom(SPLIT, Duration.ofSeconds(10));

        assertThat(publisher.sent()).anyMatch(m -> m.startsWith("🟦 BTCUSD · strefa zakupu otwarta (na sucho)")
                && m.contains("H4 wt1 -") && m.contains("< -60,0") && m.contains("gdy M15 wt1 < -50,0")
                && m.contains("koniec 3 świece H4 po dołku H4"));
        assertThat(publisher.sent()).anyMatch(m -> m.startsWith("⬜ BTCUSD · strefa zakupu zamknięta (na sucho)")
                && m.contains("zakupy: ") && m.contains("najniżej H4 wt1 -") && m.contains("konto: kapitał"));
        assertThat(publisher.sent()).anyMatch(m -> m.startsWith("🟧 BTCUSD · strefa sprzedaży otwarta (na sucho)")
                && m.contains("D1 wt1 +") && m.contains("> +40,0") && m.contains("kolejna ≥ 1% wyżej"));
        assertThat(publisher.sent()).anyMatch(m -> m.startsWith("⬜ BTCUSD · strefa sprzedaży zamknięta (na sucho)")
                && m.contains("najwyżej D1 wt1 +"));
        // The price range of a sell zone is inverted back from the mirrored cycle: low before high, both near BTC.
        // (the Polish locale groups thousands with a non-breaking space, hence \\h).
        Pattern range = Pattern.compile("cena ([\\d\\h]+,\\d{2}) – ([\\d\\h]+,\\d{2})");
        assertThat(publisher.sent().stream().filter(m -> m.contains("strefa sprzedaży zamknięta"))).isNotEmpty()
                .allSatisfy(m -> {
                    Matcher found = range.matcher(m);
                    assertThat(found.find()).as(m).isTrue();
                    double low = plNumber(found.group(1));
                    double high = plNumber(found.group(2));
                    assertThat(low).isBetween(50_000.0, high);
                    assertThat(high).isLessThan(200_000);
                });
    }

    @Test
    void aStartInsideACycleSaysWhichCycleIsRunning() {
        warmUpUntil(insideACycle(false));

        assertThat(publisher.sent()).singleElement().asString().containsPattern("strefa zakupu: trwa \\(cykl \\d+\\)");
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
        assertThat(service.zones()).isEmpty();
        assertThat(store.saved.orElseThrow().buys()).isZero();
        // signals are not acted on late, but the account still moves: a top-up that came during a gap is real money
        assertThat(publisher.sent().subList(1, publisher.sent().size()))   // after the start message
                .noneMatch(m -> m.contains("KUP") || m.contains("SPRZEDAJ") || m.contains("strefa"));
        assertThat(publisher.sent()).filteredOn(m -> m.startsWith("💰")).hasSize(1);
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

    private static AccumulationLedger.Settings ledger(double floor, double lossAtFloor, double maxLeverage,
                                                      List<AccumulationLedger.TopUp> topUps) {
        return new AccumulationLedger.Settings(500, floor, floor, lossAtFloor, maxLeverage, 0, 2.5, 0.1095, 30, 0.0125, 10,
                topUps, AccumulationLedger.SellMode.REPAY_LOAN);
    }

    private static String usd(double v) {
        return String.format(PL, "%,.2f", v);
    }

    private static int indexOf(List<String> sent, String prefix) {
        for (int i = 0; i < sent.size(); i++) {
            if (sent.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    /** When the virtual account was liquidated: the last buy acted on before the 💥 message, at the latest. */
    private Instant liquidationTime(List<String> sent) {
        Instant at = store.saved.orElseThrow().lastSignalAt();
        return at != null ? at : FROM;
    }

    private List<String> zoneMarks(boolean buy, boolean opened) {
        return service.zones().stream().filter(z -> z.buy() == buy && z.opened() == opened)
                .map(z -> z.cycle().number() + "@" + z.time()).toList();
    }

    private static double plNumber(String text) {
        return Double.parseDouble(text.replaceAll("\\h", "").replace(',', '.'));
    }

    private static int indexOf(List<String> sent, Zone z) {
        String head = (z.opened() ? "" : "⬜ ") + "BTCUSD · strefa " + (z.buy() ? "zakupu " : "sprzedaży ")
                + (z.opened() ? "otwarta" : "zamknięta");
        String cycle = "cykl " + z.cycle().number() + " · ";
        for (int i = 0; i < sent.size(); i++) {
            if (sent.get(i).contains(head) && sent.get(i).contains(cycle)) {
                return i;
            }
        }
        throw new AssertionError("no message for " + z);
    }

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
