package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import pl.tradeengine.domain.model.pairstop.PairLeg;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Pozycje subkonta z {@code clearinghouseState} — kształt odpowiedzi jak z prawdziwego API. */
class HyperliquidPairPositionSourceTest {

    private static final String BASE_URL = "https://api.hyperliquid.test";
    private static final String ADDRESS = "0xAbC0000000000000000000000000000000000002";

    private static final String STATE = """
            {"marginSummary":{"accountValue":"2034.5","totalNtlPos":"2001.2"},
             "assetPositions":[
               {"type":"oneWay","position":{"coin":"ETH","szi":"0.2934","entryPx":"3408.1",
                  "positionValue":"1001.2","unrealizedPnl":"1.24","leverage":{"type":"cross","value":5}}},
               {"type":"oneWay","position":{"coin":"BTC","szi":"-0.0104","entryPx":"96120.0",
                  "positionValue":"1000.0","unrealizedPnl":"-0.35","leverage":{"type":"cross","value":5}}}],
             "time":1766145600000}
            """;

    private MockRestServiceServer server;
    private HyperliquidPairPositionSource source;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        source = new HyperliquidPairPositionSource(new HyperliquidClient(builder.build()), BASE_URL, ADDRESS);
    }

    @Test
    void readsSignedSizesAndEntryPrices() {
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/info"))
                .andExpect(jsonPath("$.type").value("clearinghouseState"))
                .andExpect(jsonPath("$.user").value(ADDRESS))
                .andRespond(withSuccess(STATE, MediaType.APPLICATION_JSON));

        assertThat(source.positions()).containsExactly(
                new PairLeg("ETH", new BigDecimal("0.2934"), new BigDecimal("3408.1"), new BigDecimal("1.24")),
                new PairLeg("BTC", new BigDecimal("-0.0104"), new BigDecimal("96120.0"), new BigDecimal("-0.35")));
    }

    @Test
    void noPositionsIsAnEmptyList() {
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("{\"marginSummary\":{\"accountValue\":\"0\"},\"assetPositions\":[]}",
                        MediaType.APPLICATION_JSON));

        assertThat(source.positions()).isEmpty();
    }

    @Test
    void aResponseWithoutPositionsIsAFailure_notAnEmptyAccount() {
        server.expect(requestTo(BASE_URL + "/info"))
                .andRespond(withSuccess("{\"marginSummary\":{\"accountValue\":\"0\"}}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(source::positions).isInstanceOf(HyperliquidException.class);
    }

    @Test
    void anHttpErrorDoesNotLeakTheAddress() {
        server.expect(requestTo(BASE_URL + "/info")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(source::positions)
                .isInstanceOf(HyperliquidException.class)
                .hasMessageNotContaining(ADDRESS);
    }

    @Test
    void withoutAnAddressNothingIsAsked() {
        HyperliquidPairPositionSource unconfigured = new HyperliquidPairPositionSource(
                new HyperliquidClient(RestClient.builder().build()), BASE_URL, "");

        assertThatThrownBy(unconfigured::positions).hasMessageContaining("PAIR_STOP_ADDRESS");
    }
}
