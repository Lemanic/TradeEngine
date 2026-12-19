package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import pl.tradeengine.domain.model.pairstop.ClosedLeg;
import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.port.pairstop.PairPositionSource;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Zamykanie pary na danych z testnetu z 2026-12-19: long ETH 0,1285 po 1556,49 i short BTC 0,00431 po 46 300,
 * ETH to rynek 4, BTC 3 (na testnecie — na mainnecie 1 i 0). Poślizg 1%: sprzedaż ETH najniżej po
 * 1556,4·0,99 = 1540,836 → 1540,8 (w dół), kupno BTC najwyżej po 46 332·1,01 = 46 795,32 → 46 796 (w górę).
 */
class HyperliquidPairCloserTest {

    private static final String BASE_URL = "https://api.hyperliquid.test";
    private static final String ACCOUNT = "0xAbC0000000000000000000000000000000000002";
    private static final long STARTED_AT = 1797716000000L;
    /** Wykonania zleceń 11 (ETH) i 12 (BTC) w kawałkach, jak oddaje je userFillsByTime; plus obce zlecenie 99. */
    private static final String FILLS_11_12 = """
            [{"tid":1,"time":1797716000100,"coin":"ETH","px":"1555.9","sz":"0.1","side":"A","dir":"Close Long",
              "closedPnl":"-0.059","fee":"0.07","feeToken":"USDC","oid":11},
             {"tid":2,"time":1797716000100,"coin":"ETH","px":"1555.9","sz":"0.0285","side":"A","dir":"Close Long",
              "closedPnl":"-0.0168","fee":"0.02","feeToken":"USDC","oid":11},
             {"tid":3,"time":1797716000100,"coin":"BTC","px":"46340.0","sz":"0.00431","side":"B","dir":"Close Short",
              "closedPnl":"-0.1724","fee":"0.09","feeToken":"USDC","oid":12},
             {"tid":4,"time":1797715990000,"coin":"SOL","px":"80","sz":"1","side":"B","dir":"Open Long",
              "closedPnl":"0","fee":"5","feeToken":"USDC","oid":99}]
            """;
    private static final PairLeg LONG_ETH = new PairLeg("ETH", new BigDecimal("0.1285"), new BigDecimal("1556.49"));
    private static final PairLeg SHORT_BTC = new PairLeg("BTC", new BigDecimal("-0.00431"), new BigDecimal("46300.0"));
    private static final String META = """
            {"universe":[{"name":"SOL","szDecimals":2},{"name":"APT","szDecimals":2},{"name":"ATOM","szDecimals":2},
                         {"name":"BTC","szDecimals":5},{"name":"ETH","szDecimals":4}]}
            """;
    private static final String MIDS = """
            {"BTC":"46332.0","ETH":"1556.4","SOL":"80.1"}
            """;

    private MockRestServiceServer server;
    private HyperliquidClient info;
    private HyperliquidExchange exchange;
    private final Deque<Object> positionReads = new ArrayDeque<>();
    private final PairPositionSource positions = () -> {
        Object next = positionReads.removeFirst();
        if (next instanceof RuntimeException e) {
            throw e;
        }
        @SuppressWarnings("unchecked")
        List<PairLeg> legs = (List<PairLeg>) next;
        return legs;
    };

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        info = new HyperliquidClient(restClient);
        AgentKey key = AgentKey.fromConfig("0x" + "11".repeat(32)).orElseThrow();
        exchange = new HyperliquidExchange(restClient, BASE_URL, new HyperliquidSigner(key, false), () -> 1L);
    }

    private HyperliquidPairCloser closer(String vault) {
        return new HyperliquidPairCloser(info, exchange, positions, BASE_URL, ACCOUNT, vault, new BigDecimal("0.01"),
                () -> STARTED_AT);
    }

    private void expectInfo(String type, String body) {
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.type").value(type))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private static String statuses(String... statuses) {
        return "{\"status\":\"ok\",\"response\":{\"type\":\"order\",\"data\":{\"statuses\":[" + String.join(",", statuses) + "]}}}";
    }

    @Test
    void closesBothLegsInOneCall_reduceOnlyIoc_withSlippageRoundedAgainstUs() {
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.vaultAddress").value(nullValue()))
                .andExpect(jsonPath("$.action.orders.length()").value(2))
                .andExpect(jsonPath("$.action.orders[0].a").value(4))
                .andExpect(jsonPath("$.action.orders[0].b").value(false))
                .andExpect(jsonPath("$.action.orders[0].p").value("1540.8"))
                .andExpect(jsonPath("$.action.orders[0].s").value("0.1285"))
                .andExpect(jsonPath("$.action.orders[0].r").value(true))
                .andExpect(jsonPath("$.action.orders[0].t.limit.tif").value("Ioc"))
                .andExpect(jsonPath("$.action.orders[1].a").value(3))
                .andExpect(jsonPath("$.action.orders[1].b").value(true))
                .andExpect(jsonPath("$.action.orders[1].p").value("46796"))
                .andExpect(jsonPath("$.action.orders[1].s").value("0.00431"))
                .andExpect(jsonPath("$.action.orders[1].r").value(true))
                .andRespond(withSuccess(statuses(
                        "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                        "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46340.0\",\"oid\":12}}"), MediaType.APPLICATION_JSON));
        positionReads.add(List.of());
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.type").value("userFillsByTime"))
                .andExpect(jsonPath("$.user").value(ACCOUNT))
                .andExpect(jsonPath("$.startTime").value(STARTED_AT - 60_000))
                .andRespond(withSuccess(FILLS_11_12, MediaType.APPLICATION_JSON));

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        server.verify();
        assertThat(result.fullyClosed()).isTrue();
        assertThat(result.errors()).isEmpty();
        assertThat(result.fees()).as("tylko zlecenia 11 i 12, nie obce 99").isEqualByComparingTo("0.18");
        assertThat(result.closed()).extracting(ClosedLeg::coin).containsExactly("ETH", "BTC");
        // 0,1285·(1555,9 − 1556,49) − 0,00431·(46 340 − 46 300) = −0,075815 − 0,1724
        assertThat(result.realizedPnl()).isEqualByComparingTo("-0.248215");
    }

    @Test
    void whatIsLeftAfterTheFirstAttemptGetsASecondOne_atFreshPrices() {
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess(statuses(
                "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                "{\"error\":\"Order could not immediately match against any resting orders. asset=3\"}"),
                MediaType.APPLICATION_JSON));
        expectInfo("allMids", """
                {"BTC":"46400.0","ETH":"1550.0"}
                """);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.action.orders.length()").value(1))
                .andExpect(jsonPath("$.action.orders[0].a").value(3))
                .andExpect(jsonPath("$.action.orders[0].p").value("46864"))        // 46 400·1,01, w górę
                .andRespond(withSuccess(statuses(
                        "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46410.0\",\"oid\":13}}"), MediaType.APPLICATION_JSON));
        positionReads.add(List.of(SHORT_BTC));
        positionReads.add(List.of());
        expectInfo("userFillsByTime", """
                [{"tid":1,"coin":"ETH","sz":"0.1285","fee":"0.09","oid":11},
                 {"tid":2,"coin":"BTC","sz":"0.00431","fee":"0.09","oid":13}]
                """);

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        server.verify();
        assertThat(result.fullyClosed()).isTrue();
        assertThat(result.closed()).extracting(ClosedLeg::coin).containsExactly("ETH", "BTC");
        assertThat(result.errors()).singleElement().asString().startsWith("BTC: Order could not immediately match");
        assertThat(result.fees()).isEqualByComparingTo("0.18");
    }

    @Test
    void afterTwoFailedAttemptsItStops_andSaysWhatIsOpen() {
        expectInfo("meta", META);
        for (int attempt = 0; attempt < HyperliquidPairCloser.ATTEMPTS; attempt++) {
            expectInfo("allMids", MIDS);
            server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess(statuses(
                    "{\"error\":\"Order could not immediately match against any resting orders. asset=4\"}",
                    "{\"error\":\"Order could not immediately match against any resting orders. asset=3\"}"),
                    MediaType.APPLICATION_JSON));
            positionReads.add(List.of(LONG_ETH, SHORT_BTC));
        }

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        server.verify();
        assertThat(result.fullyClosed()).isFalse();
        assertThat(result.remaining()).containsExactly(LONG_ETH, SHORT_BTC);
        assertThat(result.closed()).isEmpty();
        assertThat(result.errors()).hasSize(4);
        assertThat(result.fees()).as("nic nie wykonano — nic nie zapłacono, bez pytania o fille").isZero();
    }

    @Test
    void aRejectedActionIsAnError_notAnException() {
        expectInfo("meta", META);
        for (int attempt = 0; attempt < HyperliquidPairCloser.ATTEMPTS; attempt++) {
            expectInfo("allMids", MIDS);
            server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess("""
                    {"status":"err","response":"User or API Wallet 0x0000000000000000000000000000000000000001 does not exist."}
                    """, MediaType.APPLICATION_JSON));
            positionReads.add(List.of(LONG_ETH, SHORT_BTC));
        }

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        assertThat(result.remaining()).containsExactly(LONG_ETH, SHORT_BTC);
        assertThat(result.errors()).allSatisfy(error -> assertThat(error).contains("does not exist"));
    }

    @Test
    void anUnreadablePositionAfterClosingIsUnknown_notClosed() {
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess(statuses(
                "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46340.0\",\"oid\":12}}"), MediaType.APPLICATION_JSON));
        positionReads.add(new HyperliquidException("timeout"));
        expectInfo("userFillsByTime", FILLS_11_12);

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        assertThat(result.remaining()).isNull();
        assertThat(result.fullyClosed()).isFalse();
        assertThat(result.closed()).hasSize(2);
    }

    @Test
    void onASubaccountTheOrdersCarryItsAddress() {
        String subaccount = "0x" + "ab".repeat(20);
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.vaultAddress").value(subaccount))
                .andRespond(withSuccess(statuses(
                        "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                        "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46340.0\",\"oid\":12}}"), MediaType.APPLICATION_JSON));
        positionReads.add(List.of());
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.type").value("userFillsByTime"))
                .andExpect(jsonPath("$.user").value(ACCOUNT))
                .andRespond(withSuccess(FILLS_11_12, MediaType.APPLICATION_JSON));

        assertThat(closer(subaccount).close(List.of(LONG_ETH, SHORT_BTC)).fullyClosed()).isTrue();
        server.verify();
    }

    /** Pozycje mogą zawierać inne coiny — po zamknięciu liczą się tylko nogi pary. */
    @Test
    void otherPositionsDoNotCountAsLeftOpen() {
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess(statuses(
                "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46340.0\",\"oid\":12}}"), MediaType.APPLICATION_JSON));
        positionReads.add(List.of(new PairLeg("SOL", new BigDecimal("2"), new BigDecimal("80"))));
        expectInfo("userFillsByTime", FILLS_11_12);

        assertThat(closer(null).close(List.of(LONG_ETH, SHORT_BTC)).fullyClosed()).isTrue();
    }

    private void expectBothFilled() {
        expectInfo("meta", META);
        expectInfo("allMids", MIDS);
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess(statuses(
                "{\"filled\":{\"totalSz\":\"0.1285\",\"avgPx\":\"1555.9\",\"oid\":11}}",
                "{\"filled\":{\"totalSz\":\"0.00431\",\"avgPx\":\"46340.0\",\"oid\":12}}"), MediaType.APPLICATION_JSON));
        positionReads.add(List.of());
    }

    /** Giełda pokazała dopiero część wykonań — część prowizji udawałaby całość, więc nieznane. */
    @Test
    void feesCoveringOnlyPartOfAFillAreUnknown() {
        expectBothFilled();
        expectInfo("userFillsByTime", """
                [{"tid":1,"coin":"ETH","sz":"0.1","fee":"0.07","oid":11},
                 {"tid":3,"coin":"BTC","sz":"0.00431","fee":"0.09","oid":12}]
                """);

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        assertThat(result.fullyClosed()).isTrue();
        assertThat(result.fees()).isNull();
    }

    @Test
    void unreadableFeesAreUnknown_andDoNotSpoilTheClose() {
        expectBothFilled();
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/info"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

        PairCloseResult result = closer(null).close(List.of(LONG_ETH, SHORT_BTC));

        assertThat(result.fullyClosed()).isTrue();
        assertThat(result.closed()).hasSize(2);
        assertThat(result.fees()).isNull();
    }
}
