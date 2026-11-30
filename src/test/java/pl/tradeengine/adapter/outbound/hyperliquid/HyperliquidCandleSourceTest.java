package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Mapowanie candleSnapshot na swiece domenowe. Rzeczy, ktorych z samego JSON-a nie widac:
 * ostatnia swieca w odpowiedzi jeszcze trwa, kPEPE jest wyceniane za 1000 sztuk, a waga zapytania
 * zalezy od liczby zwroconych swiec.
 */
class HyperliquidCandleSourceTest {

    private static final String BASE_URL = "https://api.hyperliquid.test";
    // 10:17:30 — swieca M5 10:15 jeszcze trwa.
    private static final Instant NOW = Instant.parse("2026-11-28T10:17:30Z");
    private static final Market BTC = new Market("BTC", new Symbol("BTCUSDT"), BigDecimal.ONE);
    private static final Market PEPE = new Market("kPEPE", new Symbol("PEPEUSDT"), new BigDecimal("0.001"));

    private MockRestServiceServer server;
    private RequestWeightBudget budget;
    private HyperliquidCandleSource source;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        budget = new RequestWeightBudget(1200, clock, d -> {
            throw new AssertionError("budzet nie powinien kazac czekac");
        });
        source = new HyperliquidCandleSource(new HyperliquidClient(builder.build()), BASE_URL, budget, clock);
    }

    private static String entry(String coin, String interval, Instant open, Duration length, String o, String h,
                                String l, String c, String v) {
        long t = open.toEpochMilli();
        return """
                {"t":%d,"T":%d,"s":"%s","i":"%s","o":"%s","c":"%s","h":"%s","l":"%s","v":"%s","n":42}"""
                .formatted(t, t + length.toMillis() - 1, coin, interval, o, c, h, l, v);
    }

    @Test
    void asksForTheRequestedCoinIntervalAndRange_upToNow() {
        Instant from = Instant.parse("2026-11-28T10:00:00Z");
        server.expect(requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.type").value("candleSnapshot"))
                .andExpect(jsonPath("$.req.coin").value("xyz:XYZ100"))
                .andExpect(jsonPath("$.req.interval").value("5m"))
                .andExpect(jsonPath("$.req.startTime").value(from.toEpochMilli()))
                .andExpect(jsonPath("$.req.endTime").value(NOW.toEpochMilli()))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        List<Candle> candles = source.fetchClosed(new Market("xyz:XYZ100", new Symbol("XYZ100"), BigDecimal.ONE),
                Timeframe.M5, from);

        assertThat(candles).isEmpty();
        server.verify();
    }

    @Test
    void mapsEveryField_andDropsTheCandleThatIsStillOpen() {
        Duration m5 = Duration.ofMinutes(5);
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("[" + String.join(",",
                        entry("BTC", "5m", Instant.parse("2026-11-28T10:05:00Z"), m5, "100.5", "102", "99", "101", "3.25"),
                        entry("BTC", "5m", Instant.parse("2026-11-28T10:10:00Z"), m5, "101", "103", "100", "102.5", "1"),
                        entry("BTC", "5m", Instant.parse("2026-11-28T10:15:00Z"), m5, "102.5", "104", "102", "103", "0.5"))
                        + "]", MediaType.APPLICATION_JSON));

        List<Candle> candles = source.fetchClosed(BTC, Timeframe.M5, Instant.parse("2026-11-28T10:05:00Z"));

        assertThat(candles).extracting(Candle::openTime)
                .containsExactly(Instant.parse("2026-11-28T10:05:00Z"), Instant.parse("2026-11-28T10:10:00Z"));
        Candle first = candles.get(0);
        assertThat(first.symbol()).isEqualTo(new Symbol("BTCUSDT"));
        assertThat(first.timeframe()).isEqualTo(Timeframe.M5);
        assertThat(first.open()).isEqualByComparingTo("100.5");
        assertThat(first.high()).isEqualByComparingTo("102");
        assertThat(first.low()).isEqualByComparingTo("99");
        assertThat(first.close()).isEqualByComparingTo("101");
        assertThat(first.volume()).isEqualByComparingTo("3.25");
    }

    @Test
    void keepsACandleThatClosedExactlyNow() {
        // Granica "zamknieta": swieca 10:10-10:15 przy zegarze rownym 10:15:00 jest juz zamknieta
        // i ma zostac — koniec swiecy jest wylaczny.
        Clock atClose = Clock.fixed(Instant.parse("2026-11-28T10:15:00Z"), ZoneOffset.UTC);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer localServer = MockRestServiceServer.bindTo(builder).build();
        HyperliquidCandleSource local = new HyperliquidCandleSource(new HyperliquidClient(builder.build()),
                BASE_URL, new RequestWeightBudget(1200, atClose, d -> { }), atClose);
        localServer.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("[" + entry("BTC", "5m", Instant.parse("2026-11-28T10:10:00Z"),
                        Duration.ofMinutes(5), "1", "1", "1", "1", "1") + "]", MediaType.APPLICATION_JSON));

        assertThat(local.fetchClosed(BTC, Timeframe.M5, Instant.parse("2026-11-28T10:10:00Z"))).hasSize(1);
    }

    @Test
    void dropsACandleOpenedBeforeTheRequestedStart() {
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("[" + entry("BTC", "1h", Instant.parse("2026-11-28T08:00:00Z"),
                        Duration.ofHours(1), "1", "1", "1", "1", "1") + "]", MediaType.APPLICATION_JSON));

        assertThat(source.fetchClosed(BTC, Timeframe.H1, Instant.parse("2026-11-28T09:00:00Z"))).isEmpty();
    }

    @Test
    void returnsCandlesOldestFirst_evenIfTheApiDoesNot() {
        Duration h1 = Duration.ofHours(1);
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("[" + String.join(",",
                        entry("BTC", "1h", Instant.parse("2026-11-28T08:00:00Z"), h1, "1", "1", "1", "1", "1"),
                        entry("BTC", "1h", Instant.parse("2026-11-28T07:00:00Z"), h1, "1", "1", "1", "1", "1"))
                        + "]", MediaType.APPLICATION_JSON));

        assertThat(source.fetchClosed(BTC, Timeframe.H1, Instant.parse("2026-11-28T07:00:00Z")))
                .extracting(Candle::openTime)
                .containsExactly(Instant.parse("2026-11-28T07:00:00Z"), Instant.parse("2026-11-28T08:00:00Z"));
    }

    @Test
    void convertsAThousandTokenMarketToThePriceOfOneToken() {
        // kPEPE 0.004123 za 1000 PEPE = 0.000004123 za sztuke; wolumen 2.5 kPEPE = 2500 PEPE.
        server.expect(requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.req.coin").value("kPEPE"))
                .andRespond(withSuccess("[" + entry("kPEPE", "5m", Instant.parse("2026-11-28T10:00:00Z"),
                        Duration.ofMinutes(5), "0.004123", "0.0042", "0.0041", "0.00415", "2.5") + "]",
                        MediaType.APPLICATION_JSON));

        Candle candle = source.fetchClosed(PEPE, Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z")).get(0);

        assertThat(candle.symbol()).isEqualTo(new Symbol("PEPEUSDT"));
        assertThat(candle.open()).isEqualByComparingTo("0.000004123");
        assertThat(candle.high()).isEqualByComparingTo("0.0000042");
        assertThat(candle.low()).isEqualByComparingTo("0.0000041");
        assertThat(candle.close()).isEqualByComparingTo("0.00000415");
        assertThat(candle.volume()).isEqualByComparingTo("2500");
    }

    @Test
    void chargesTwentyUpFront_andOnePerStartedSixtyCandlesAfterTheResponse() {
        StringBuilder body = new StringBuilder("[");
        Instant start = Instant.parse("2026-11-20T00:00:00Z");
        for (int i = 0; i < 61; i++) {
            if (i > 0) {
                body.append(',');
            }
            body.append(entry("BTC", "5m", start.plus(Duration.ofMinutes(5L * i)), Duration.ofMinutes(5),
                    "1", "1", "1", "1", "1"));
        }
        server.expect(requestTo(BASE_URL + "/info")).andRespond(withSuccess(body + "]", MediaType.APPLICATION_JSON));

        source.fetchClosed(BTC, Timeframe.M5, start);

        // 1200 - 20 - ceil(61/60)=2
        assertThat(budget.available()).isCloseTo(1178, within(1e-9));
        assertThat(HyperliquidCandleSource.itemWeight(5000)).isEqualTo(84);
        assertThat(HyperliquidCandleSource.itemWeight(0)).isZero();
    }

    @Test
    void refusesTimeframesThatAreNotTakenNatively_withoutCallingTheApi() {
        for (Timeframe tf : List.of(Timeframe.D2, Timeframe.D3, Timeframe.W1)) {
            assertThatThrownBy(() -> source.fetchClosed(BTC, tf, NOW.minus(Duration.ofDays(30))))
                    .as(tf.name()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(source.nativeTimeframes()).doesNotContain(Timeframe.D2, Timeframe.D3, Timeframe.W1)
                .contains(Timeframe.M5, Timeframe.M15, Timeframe.M30, Timeframe.H1, Timeframe.H2,
                        Timeframe.H4, Timeframe.H8, Timeframe.H12, Timeframe.D1);
        server.verify();
    }

    @Test
    void mapsEveryNativeTimeframeToItsHyperliquidCode() {
        assertThat(HyperliquidCandleSource.interval(Timeframe.M5)).isEqualTo("5m");
        assertThat(HyperliquidCandleSource.interval(Timeframe.M15)).isEqualTo("15m");
        assertThat(HyperliquidCandleSource.interval(Timeframe.M30)).isEqualTo("30m");
        assertThat(HyperliquidCandleSource.interval(Timeframe.H1)).isEqualTo("1h");
        assertThat(HyperliquidCandleSource.interval(Timeframe.H2)).isEqualTo("2h");
        assertThat(HyperliquidCandleSource.interval(Timeframe.H4)).isEqualTo("4h");
        assertThat(HyperliquidCandleSource.interval(Timeframe.H8)).isEqualTo("8h");
        assertThat(HyperliquidCandleSource.interval(Timeframe.H12)).isEqualTo("12h");
        assertThat(HyperliquidCandleSource.interval(Timeframe.D1)).isEqualTo("1d");
    }

    @Test
    void doesNotCallTheApi_whenTheRangeStartsNowOrLater() {
        assertThat(source.fetchClosed(BTC, Timeframe.M5, NOW)).isEmpty();
        server.verify();
    }

    @Test
    void anHttpErrorBecomesAHyperliquidException() {
        server.expect(requestTo(BASE_URL + "/info")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> source.fetchClosed(BTC, Timeframe.M5, NOW.minus(Duration.ofHours(1))))
                .isInstanceOf(HyperliquidException.class)
                .hasMessageContaining("429");
    }

    @Test
    void aCandleWithAMissingPriceIsAnError_notAZero() {
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("""
                        [{"t":1795860000000,"T":1795860299999,"s":"BTC","i":"5m","o":"1","h":"1","l":"1","v":"1","n":1}]""",
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> source.fetchClosed(BTC, Timeframe.M5, Instant.ofEpochMilli(1795860000000L)))
                .isInstanceOf(HyperliquidException.class);
    }
}
