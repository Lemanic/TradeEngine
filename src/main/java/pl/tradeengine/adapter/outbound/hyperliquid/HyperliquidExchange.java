package pl.tradeengine.adapter.outbound.hyperliquid;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Zlecenia na Hyperliquid ({@code POST /exchange}) podpisane kluczem agenta: złożenie i anulowanie. Agent handluje
 * za konto, które go zatwierdziło; {@code vaultAddress} przekierowuje zlecenie na subkonto tego konta.
 *
 * <p>Akcja budowana jest jako {@code LinkedHashMap} w kolejności pól z SDK, bo z niej liczony jest podpis
 * ({@link HyperliquidSigner}). Nonce to milisekundy, ściśle rosnące — dwa zlecenia w tej samej milisekundzie
 * dostałyby ten sam nonce, a giełda drugie odrzuca.
 */
public class HyperliquidExchange {

    public enum Tif {
        /** Zostaje w księdze do anulowania. */
        GTC("Gtc"),
        /** Bierze, co jest w księdze do limitu ceny, resztę anuluje — tak zamyka się nogę. */
        IOC("Ioc"),
        /** Tylko do księgi: gdyby miało się wykonać od razu, giełda je odrzuca. Bezpieczne zlecenie testowe. */
        ALO("Alo");

        private final String wire;

        Tif(String wire) {
            this.wire = wire;
        }
    }

    /**
     * @param cloid własny identyfikator zlecenia, {@code 0x} + 32 znaki hex, albo {@code null}
     */
    public record Order(int asset, boolean buy, BigDecimal price, BigDecimal size, boolean reduceOnly, Tif tif,
                        String cloid) {
    }

    public sealed interface OrderResult permits Resting, Filled, Rejected {
    }

    public record Resting(long oid) implements OrderResult {
    }

    public record Filled(long oid, BigDecimal totalSize, BigDecimal averagePrice) implements OrderResult {
    }

    public record Rejected(String error) implements OrderResult {
    }

    private final RestClient restClient;
    private final String baseUrl;
    private final HyperliquidSigner signer;
    private final LongSupplier clockMillis;
    private final AtomicLong lastNonce = new AtomicLong();

    public HyperliquidExchange(RestClient restClient, String baseUrl, HyperliquidSigner signer, LongSupplier clockMillis) {
        this.restClient = restClient;
        this.baseUrl = baseUrl;
        this.signer = signer;
        this.clockMillis = clockMillis;
    }

    /** Wyniki w kolejności zleceń. {@code vaultAddress} = subkonto albo {@code null} dla konta agenta. */
    public List<OrderResult> place(List<Order> orders, String vaultAddress) {
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "order");
        action.put("orders", orders.stream().map(HyperliquidExchange::wire).toList());
        action.put("grouping", "na");
        JsonNode statuses = send(action, vaultAddress, "order");
        List<OrderResult> results = new ArrayList<>();
        for (JsonNode status : statuses) {
            if (status.has("resting")) {
                results.add(new Resting(status.get("resting").get("oid").asLong()));
            } else if (status.has("filled")) {
                JsonNode filled = status.get("filled");
                results.add(new Filled(filled.get("oid").asLong(), new BigDecimal(filled.get("totalSz").asText()),
                        new BigDecimal(filled.get("avgPx").asText())));
            } else {
                results.add(new Rejected(status.path("error").asText(status.toString())));
            }
        }
        if (results.size() != orders.size()) {
            throw new HyperliquidException("Hyperliquid zwrocil " + results.size() + " statusow na " + orders.size()
                    + " zlecen");
        }
        return results;
    }

    /** {@code null} = anulowane, inaczej błąd giełdy (np. zlecenie już wykonane). */
    public String cancel(int asset, long oid, String vaultAddress) {
        Map<String, Object> cancel = new LinkedHashMap<>();
        cancel.put("a", asset);
        cancel.put("o", oid);
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "cancel");
        action.put("cancels", List.of(cancel));
        JsonNode status = send(action, vaultAddress, "cancel").path(0);
        return "success".equals(status.asText()) ? null : status.path("error").asText(status.toString());
    }

    static Map<String, Object> wire(Order order) {
        Map<String, Object> limit = new LinkedHashMap<>();
        limit.put("tif", order.tif().wire);
        Map<String, Object> type = new LinkedHashMap<>();
        type.put("limit", limit);
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("a", order.asset());
        wire.put("b", order.buy());
        wire.put("p", HyperliquidWire.toWire(order.price()));
        wire.put("s", HyperliquidWire.toWire(order.size()));
        wire.put("r", order.reduceOnly());
        wire.put("t", type);
        if (order.cloid() != null) {
            wire.put("c", order.cloid());
        }
        return wire;
    }

    private JsonNode send(Map<String, Object> action, String vaultAddress, String kind) {
        long nonce = nextNonce();
        HyperliquidSigner.Signature signature = signer.sign(action, nonce, vaultAddress);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", action);
        body.put("nonce", nonce);
        body.put("signature", Map.of("r", signature.r(), "s", signature.s(), "v", signature.v()));
        body.put("vaultAddress", vaultAddress);
        body.put("expiresAfter", null);
        JsonNode response;
        try {
            response = restClient.post()
                    .uri(baseUrl + "/exchange")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, clientResponse) -> {
                        throw new HyperliquidException("Hyperliquid odpowiedzial HTTP "
                                + clientResponse.getStatusCode().value() + " na " + kind);
                    })
                    .body(JsonNode.class);
        } catch (RestClientException e) {
            throw new HyperliquidException("Hyperliquid nieosiagalny dla " + kind + ": " + e.getMessage(), e);
        }
        if (response == null) {
            throw new HyperliquidException("Pusta odpowiedz na " + kind);
        }
        if (!"ok".equals(response.path("status").asText())) {
            // Np. "User or API Wallet 0x… does not exist." — źle podpisane albo agent niezatwierdzony.
            throw new HyperliquidException("Hyperliquid odrzucil " + kind + ": " + response.path("response").asText(response.toString()));
        }
        return response.path("response").path("data").path("statuses");
    }

    private long nextNonce() {
        return lastNonce.updateAndGet(last -> Math.max(clockMillis.getAsLong(), last + 1));
    }
}
