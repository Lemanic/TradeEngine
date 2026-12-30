package pl.tradeengine.application.service.portfolio;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.application.service.candle.InMemoryCandleRepository;
import pl.tradeengine.application.service.candle.LiveCandles;
import pl.tradeengine.application.service.portfolio.MarketPriceService.AssetOverview;
import pl.tradeengine.application.service.portfolio.MarketPriceService.Definition;
import pl.tradeengine.application.service.portfolio.MarketPriceService.Extreme;
import pl.tradeengine.application.service.portfolio.MarketPriceService.Overview;
import pl.tradeengine.application.service.portfolio.MarketPriceService.Point;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.portfolio.HistoryRange;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MarketPriceServiceTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Symbol TAO = new Symbol("TAOBUSD");
    private static final Definition BTC_DEF = new Definition("BTC", "Bitcoin", BTC, Optional.empty());
    private static final Instant NOW = Instant.parse("2026-12-30T11:20:03Z");

    private InMemoryCandleRepository candles;

    @BeforeEach
    void setUp() {
        candles = new InMemoryCandleRepository();
    }

    /** BTC: niższy low przed szczytem, szczyt 6.10.2025, dołek 5.12.2026, dziś świece M5. */
    private void btcHistory() {
        candles.saveAll(List.of(
                daily(BTC, "2025-06-01", "100000", "30000", "90000"),
                daily(BTC, "2025-10-05", "120000", "118000", "119000"),
                daily(BTC, "2025-10-06", "126080", "121000", "124000"),
                daily(BTC, "2026-12-05", "43000", "41000", "42000"),
                daily(BTC, "2026-12-29", "45000", "43500", "44000"),
                m5(BTC, "2026-12-30T11:05:00Z", "44450", "44300", "44350"),
                m5(BTC, "2026-12-30T11:10:00Z", "44450", "44300", "44400")));
    }

    @Test
    void athIsTheHighestHighAndTheLowCountsOnlyAfterIt() {
        btcHistory();

        AssetOverview btc = single(service(new LiveCandles(clockAt(NOW))).overview(HistoryRange.D30));

        assertThat(btc.ath()).isEqualTo(new Extreme(new BigDecimal("126080.00"), day("2025-10-06")));
        // 30 000 z czerwca 2025 jest niżej, ale przed szczytem — to nie jest dołek tej bessy.
        assertThat(btc.low()).isEqualTo(new Extreme(new BigDecimal("41000.00"), day("2026-12-05")));
    }

    @Test
    void withoutTheStreamThePriceIsTheCloseOfTheLastStoredCandle() {
        btcHistory();

        AssetOverview btc = single(service(new LiveCandles(clockAt(NOW))).overview(HistoryRange.D30));

        assertThat(btc.price()).isEqualByComparingTo("44400");
        assertThat(btc.priceAt()).isEqualTo(Instant.parse("2026-12-30T11:15:00Z"));
        assertThat(btc.live()).isFalse();
        assertThat(btc.fromAth()).isEqualByComparingTo("-64.7843");
        assertThat(btc.fromLow()).isEqualByComparingTo("8.2927");
        assertThat(btc.lowToAth()).isEqualByComparingTo("3.9962");
    }

    @Test
    void aNewLowInTheLiveCandleShowsAtOnce() {
        btcHistory();
        LiveCandles live = new LiveCandles(clockAt(NOW));
        live.onLiveUpdate(m5(BTC, "2026-12-30T11:20:00Z", "44400", "39000", "39500"));

        AssetOverview btc = single(service(live).overview(HistoryRange.D30));

        assertThat(btc.price()).isEqualByComparingTo("39500");
        assertThat(btc.priceAt()).isEqualTo(NOW);
        assertThat(btc.live()).isTrue();
        assertThat(btc.low()).isEqualTo(new Extreme(new BigDecimal("39000.00"), Instant.parse("2026-12-30T11:20:00Z")));
    }

    @Test
    void aNewLowInTodaysClosedM5CandlesCountsBeforeTheDayCloses() {
        btcHistory();
        candles.saveAll(List.of(m5(BTC, "2026-12-30T08:00:00Z", "44000", "40500", "43000")));

        AssetOverview btc = single(service(new LiveCandles(clockAt(NOW))).overview(HistoryRange.D30));

        assertThat(btc.low()).isEqualTo(new Extreme(new BigDecimal("40500.00"), Instant.parse("2026-12-30T08:00:00Z")));
    }

    @Test
    void aStreamThatWentQuietIsNotLive() {
        btcHistory();
        LiveCandles live = new LiveCandles(clockAt(NOW));
        live.onLiveUpdate(m5(BTC, "2026-12-30T11:20:00Z", "44500", "44400", "44450"));
        MarketPriceService service = new MarketPriceService(List.of(BTC_DEF), candles, live,
                clockAt(NOW.plus(MarketPriceService.LIVE_MAX_AGE).plusSeconds(1)));

        AssetOverview btc = single(service.overview(HistoryRange.D30));

        assertThat(btc.price()).isEqualByComparingTo("44450");
        assertThat(btc.priceAt()).isEqualTo(NOW);
        assertThat(btc.live()).isFalse();
    }

    @Test
    void theSeedStandsForAnAthBeforeTheHistoryAndTheLowCountsFromIt() {
        candles.saveAll(List.of(
                daily(TAO, "2024-05-01", "600", "400", "450"),
                daily(TAO, "2026-12-04", "150", "132", "140"),
                daily(TAO, "2026-12-29", "165", "155", "160")));
        Definition tao = new Definition("TAO", "Bittensor", TAO,
                Optional.of(new Extreme(new BigDecimal("780"), day("2024-04-11"))));
        MarketPriceService service = new MarketPriceService(List.of(tao), candles, new LiveCandles(clockAt(NOW)),
                clockAt(NOW));

        AssetOverview overview = single(service.overview(HistoryRange.D30));

        assertThat(overview.ath()).isEqualTo(new Extreme(new BigDecimal("780.00"), day("2024-04-11")));
        assertThat(overview.low()).isEqualTo(new Extreme(new BigDecimal("132.00"), day("2026-12-04")));
        assertThat(overview.price()).isEqualByComparingTo("160");
        assertThat(overview.fromAth()).isEqualByComparingTo("-79.4872");
    }

    @Test
    void aCandleAboveTheSeedReplacesIt() {
        candles.saveAll(List.of(
                daily(TAO, "2025-01-01", "800", "700", "750"),
                daily(TAO, "2026-12-04", "150", "132", "140")));
        Definition tao = new Definition("TAO", "Bittensor", TAO,
                Optional.of(new Extreme(new BigDecimal("780"), day("2024-04-11"))));
        MarketPriceService service = new MarketPriceService(List.of(tao), candles, new LiveCandles(clockAt(NOW)),
                clockAt(NOW));

        assertThat(single(service.overview(HistoryRange.D30)).ath())
                .isEqualTo(new Extreme(new BigDecimal("800.00"), day("2025-01-01")));
    }

    @Test
    void atAFreshAthThereIsNoLowYetAndNoPositionOnTheBar() {
        btcHistory();
        LiveCandles live = new LiveCandles(clockAt(NOW));
        live.onLiveUpdate(m5(BTC, "2026-12-30T11:20:00Z", "130000", "44400", "130000"));

        AssetOverview btc = single(service(live).overview(HistoryRange.D30));

        assertThat(btc.ath().value()).isEqualByComparingTo("130000");
        assertThat(btc.low().value()).isEqualByComparingTo("130000");
        assertThat(btc.fromAth()).isEqualByComparingTo("0");
        assertThat(btc.fromLow()).isEqualByComparingTo("0");
        assertThat(btc.lowToAth()).isNull();
    }

    @Test
    void theChartTakesTheRangesCandlesAndEndsOnThePrice() {
        btcHistory();
        candles.saveAll(List.of(
                h4(BTC, "2026-11-30T04:00:00Z", "46500"),   // kończy się 08:00, przed oknem 30 dni
                h4(BTC, "2026-11-30T08:00:00Z", "46000"),
                h4(BTC, "2026-12-05T00:00:00Z", "41500"),
                h4(BTC, "2026-12-30T04:00:00Z", "44200")));

        Overview overview = service(new LiveCandles(clockAt(NOW))).overview(HistoryRange.D30);
        AssetOverview btc = single(overview);

        assertThat(overview.interval()).isEqualTo("4h");
        assertThat(btc.points()).containsExactly(
                new Point(Instant.parse("2026-11-30T12:00:00Z"), new BigDecimal("46000.00")),
                new Point(Instant.parse("2026-12-05T04:00:00Z"), new BigDecimal("41500.00")),
                new Point(Instant.parse("2026-12-30T08:00:00Z"), new BigDecimal("44200.00")),
                new Point(Instant.parse("2026-12-30T11:15:00Z"), new BigDecimal("44400.00")));
        assertThat(btc.change().abs()).isEqualByComparingTo("-1600");
        assertThat(btc.change().pct()).isEqualByComparingTo("-3.4783");
    }

    @Test
    void allIsOnePointPerWeek() {
        candles.saveAll(List.of(
                daily(BTC, "2026-12-14", "100", "90", "95"),     // poniedziałek
                daily(BTC, "2026-12-17", "100", "90", "96"),
                daily(BTC, "2026-12-21", "100", "90", "97"),     // następny poniedziałek
                daily(BTC, "2026-12-27", "100", "90", "98"),
                daily(BTC, "2026-12-29", "100", "90", "99")));

        Overview overview = service(new LiveCandles(clockAt(NOW))).overview(HistoryRange.ALL);

        assertThat(overview.interval()).isEqualTo("1w");
        assertThat(single(overview).points()).extracting(Point::value).containsExactly(
                new BigDecimal("96.00"), new BigDecimal("98.00"), new BigDecimal("99.00"));
    }

    @Test
    void anAssetWithoutCandlesIsLeftOutAndTheOrderIsKept() {
        btcHistory();
        candles.saveAll(List.of(daily(TAO, "2026-12-29", "165", "155", "160")));
        Definition tao = new Definition("TAO", "Bittensor", TAO, Optional.empty());
        Definition eth = new Definition("ETH", "Ethereum", new Symbol("ETHUSD"), Optional.empty());
        MarketPriceService service = new MarketPriceService(List.of(tao, eth, BTC_DEF), candles,
                new LiveCandles(clockAt(NOW)), clockAt(NOW));

        assertThat(service.overview(HistoryRange.D7).assets()).extracting(AssetOverview::asset)
                .containsExactly("TAO", "BTC");
    }

    private MarketPriceService service(LiveCandles live) {
        return new MarketPriceService(List.of(BTC_DEF), candles, live, clockAt(NOW));
    }

    private static AssetOverview single(Overview overview) {
        assertThat(overview.assets()).hasSize(1);
        return overview.assets().getFirst();
    }

    private static Clock clockAt(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    private static Instant day(String date) {
        return Instant.parse(date + "T00:00:00Z");
    }

    private static Candle daily(Symbol symbol, String date, String high, String low, String close) {
        return candle(symbol, Timeframe.D1, day(date), high, low, close);
    }

    private static Candle h4(Symbol symbol, String open, String close) {
        return candle(symbol, Timeframe.H4, Instant.parse(open), close, close, close);
    }

    private static Candle m5(Symbol symbol, String open, String high, String low, String close) {
        return candle(symbol, Timeframe.M5, Instant.parse(open), high, low, close);
    }

    private static Candle candle(Symbol symbol, Timeframe tf, Instant open, String high, String low, String close) {
        return new Candle(symbol, tf, open, new BigDecimal(close), new BigDecimal(high), new BigDecimal(low),
                new BigDecimal(close), BigDecimal.ONE);
    }
}
