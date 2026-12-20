package pl.tradeengine.adapter.outbound.hyperliquid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Filled;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Order;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Rejected;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Resting;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Tif;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Zlecenia: akcja zbudowana z {@link Order} jest identyczna z akcją SDK (te same wektory co podpis), ciało
 * {@code /exchange} ma podpis tej akcji, a odpowiedzi — w kształcie z dokumentacji — zamieniają się na wyniki.
 */
class HyperliquidExchangeTest {

    private static final String BASE_URL = "https://api.hyperliquid.test";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AgentKey KEY = AgentKey.fromConfig("0x" + "11".repeat(32)).orElseThrow();

    private MockRestServiceServer server;
    private HyperliquidExchange exchange;
    private long now = 1797714000000L;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        exchange = new HyperliquidExchange(builder.build(), BASE_URL, new HyperliquidSigner(KEY, false), () -> now);
    }

    private static JsonNode vector(String name) {
        for (JsonNode vector : HyperliquidSignerTest.cases()) {
            if (vector.get("name").asText().equals(name)) {
                return vector;
            }
        }
        throw new IllegalArgumentException(name);
    }

    @Test
    void orderWireMatchesTheSdk_limitGtc() {
        Order order = new Order(4, true, new BigDecimal("1000.50"), new BigDecimal("0.12850"), false, Tif.GTC, null);
        Map<String, Object> sdk = HyperliquidSignerTest.action(vector("limitBuyGtc"));
        assertThat(List.of(HyperliquidExchange.wire(order))).isEqualTo(sdk.get("orders"));
        // Kolejność kluczy jest częścią podpisu — equals na mapach jej nie widzi, bajty msgpack tak.
        assertThat(HyperliquidMsgpack.pack(HyperliquidExchange.wire(order)))
                .isEqualTo(HyperliquidMsgpack.pack(((List<?>) sdk.get("orders")).getFirst()));
    }

    @Test
    void orderWireMatchesTheSdk_closingAPairWithIocReduceOnly() {
        List<Map<String, Object>> wires = List.of(
                HyperliquidExchange.wire(new Order(3, true, new BigDecimal("48615"), new BigDecimal("0.00431"), true,
                        Tif.IOC, "0x00000000000000000000000000000001")),
                HyperliquidExchange.wire(new Order(4, false, new BigDecimal("1478.7"), new BigDecimal("0.1285"), true,
                        Tif.IOC, null)));
        Object sdk = HyperliquidSignerTest.action(vector("closePairIocReduceOnly")).get("orders");
        assertThat(HyperliquidMsgpack.pack(wires)).isEqualTo(HyperliquidMsgpack.pack(sdk));
    }

    @Test
    void placeSendsASignedActionAndReadsEveryStatus() {
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.action.type").value("order"))
                .andExpect(jsonPath("$.action.grouping").value("na"))
                .andExpect(jsonPath("$.action.orders[0].p").value("1000.5"))
                .andExpect(jsonPath("$.nonce").value(now))
                .andExpect(jsonPath("$.signature.v").isNumber())
                .andExpect(jsonPath("$.signature.r").value(org.hamcrest.Matchers.startsWith("0x")))
                .andExpect(jsonPath("$.vaultAddress").value(org.hamcrest.Matchers.nullValue()))
                .andRespond(withSuccess("""
                        {"status":"ok","response":{"type":"order","data":{"statuses":[
                          {"resting":{"oid":77738308}},
                          {"filled":{"totalSz":"0.02","avgPx":"1891.4","oid":77747314}},
                          {"error":"Order must have minimum value of $10."}]}}}
                        """, MediaType.APPLICATION_JSON));
        Order order = new Order(4, true, new BigDecimal("1000.5"), new BigDecimal("0.1285"), false, Tif.GTC, null);

        assertThat(exchange.place(List.of(order, order, order), null)).containsExactly(
                new Resting(77738308),
                new Filled(77747314, new BigDecimal("0.02"), new BigDecimal("1891.4")),
                new Rejected("Order must have minimum value of $10."));
        server.verify();
    }

    @Test
    void theSubaccountGoesIntoTheBody() {
        String vault = "0x" + "ab".repeat(20);
        server.expect(requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.vaultAddress").value(vault))
                .andRespond(withSuccess("""
                        {"status":"ok","response":{"type":"order","data":{"statuses":[{"resting":{"oid":1}}]}}}
                        """, MediaType.APPLICATION_JSON));
        exchange.place(List.of(new Order(4, true, BigDecimal.ONE, BigDecimal.TEN, false, Tif.ALO, null)), vault);
        server.verify();
    }

    @Test
    void aRejectedActionThrows_withTheExchangesReason() {
        server.expect(requestTo(BASE_URL + "/exchange")).andRespond(withSuccess("""
                {"status":"err","response":"User or API Wallet 0x0000000000000000000000000000000000000001 does not exist."}
                """, MediaType.APPLICATION_JSON));
        Order order = new Order(4, true, BigDecimal.ONE, BigDecimal.TEN, false, Tif.ALO, null);

        assertThatThrownBy(() -> exchange.place(List.of(order), null))
                .isInstanceOf(HyperliquidException.class)
                .hasMessageContaining("does not exist");
    }

    @Test
    void cancel_successIsNull_otherwiseTheError() {
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange"))
                .andExpect(jsonPath("$.action.type").value("cancel"))
                .andExpect(jsonPath("$.action.cancels[0].a").value(4))
                .andExpect(jsonPath("$.action.cancels[0].o").value(77738308))
                .andRespond(withSuccess("""
                        {"status":"ok","response":{"type":"cancel","data":{"statuses":["success"]}}}
                        """, MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.once(), requestTo(BASE_URL + "/exchange")).andRespond(withSuccess("""
                {"status":"ok","response":{"type":"cancel","data":{"statuses":[
                  {"error":"Order was never placed, already canceled, or filled."}]}}}
                """, MediaType.APPLICATION_JSON));

        assertThat(exchange.cancel(4, 77738308, null)).isNull();
        assertThat(exchange.cancel(4, 77738308, null)).contains("already canceled");
    }

    /** Dwa zlecenia w tej samej milisekundzie: drugie dostaje nonce +1, nie ten sam (giełda by je odrzuciła). */
    @Test
    void noncesStrictlyIncreaseWithinOneMillisecond() throws Exception {
        List<Long> nonces = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            server.expect(requestTo(BASE_URL + "/exchange")).andRespond(request -> {
                nonces.add(JSON.readTree(request.getBody().toString()).get("nonce").asLong());
                return withSuccess("""
                        {"status":"ok","response":{"type":"cancel","data":{"statuses":["success"]}}}
                        """, MediaType.APPLICATION_JSON).createResponse(request);
            });
        }
        exchange.cancel(4, 1, null);
        exchange.cancel(4, 2, null);
        now += 10;
        exchange.cancel(4, 3, null);

        assertThat(nonces).containsExactly(1797714000000L, 1797714000001L, 1797714000010L);
    }
}
