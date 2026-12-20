package pl.tradeengine.adapter.outbound.hyperliquid;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.CandleEntry;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.ClearinghouseState;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.DelegatorSummary;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.Fill;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.OrderStatus;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.PerpMeta;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.SpotClearinghouseState;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.SpotMeta;

import java.util.Map;

/**
 * Reads an address's state from Hyperliquid's public {@code /info} endpoint — no API key, one
 * POST per query type, the address in the body.
 *
 * <p>Capital on Hyperliquid sits in three places that no single call covers, hence three of the
 * methods here: perp account equity, spot token balances and delegated (staked) HYPE. Vault
 * deposits and sub-accounts would be a fourth and fifth; this wallet has neither (checked:
 * {@code []} and {@code null}), so they are deliberately not read.
 *
 * <p>The remaining three serve the fill notifications rather than the portfolio: realised fills,
 * the order behind a fill (a fill does not say whether it came from a market or a limit order) and
 * the spot market dictionary that turns a fill's {@code "@107"} into a readable ticker.
 */
public class HyperliquidClient {

    private static final String INFO_PATH = "/info";

    private final RestClient restClient;

    public HyperliquidClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /** Perp account equity in USD, after unrealised PnL. */
    public ClearinghouseState perpState(String baseUrl, String address) {
        return post(baseUrl, "clearinghouseState", address, ClearinghouseState.class);
    }

    /** Spot token balances. */
    public SpotClearinghouseState spotState(String baseUrl, String address) {
        return post(baseUrl, "spotClearinghouseState", address, SpotClearinghouseState.class);
    }

    /** Staked HYPE. */
    public DelegatorSummary stakingState(String baseUrl, String address) {
        return post(baseUrl, "delegatorSummary", address, DelegatorSummary.class);
    }

    /**
     * Zrealizowane zlecenia od {@code startTimeMs} <em>włącznie</em> — spot i perpy w jednej
     * odpowiedzi, maksymalnie 2000 na raz (API pamięta 10000 najnowszych).
     *
     * <p>{@code aggregateByTime: false} zostawia fille surowe, każdy z własnym {@code tid}.
     * Sklejanie po czasie zepsułoby dedup: jedno zlecenie zrealizowane w kilku kawałkach
     * dostawałoby za każdym razem inny identyfikator.
     */
    public Fill[] userFillsByTime(String baseUrl, String address, long startTimeMs) {
        return post(baseUrl, "userFillsByTime",
                Map.of("type", "userFillsByTime",
                        "user", address,
                        "startTime", startTimeMs,
                        "aggregateByTime", false),
                Fill[].class);
    }

    /**
     * Zlecenie, z którego powstał fill. Waży 2 w limicie 1200/min (większość zapytań waży 20),
     * więc pytanie o każdy nowy fill nie ma znaczenia dla limitów.
     */
    public OrderStatus orderStatus(String baseUrl, String address, long oid) {
        return post(baseUrl, "orderStatus",
                Map.of("type", "orderStatus", "user", address, "oid", oid),
                OrderStatus.class);
    }

    /**
     * Świece jednego rynku z przedziału {@code [startTimeMs, endTimeMs]}. Hyperliquid oddaje
     * najwyżej <b>5000 najnowszych</b> — starszych z API nie da się pobrać, także stronicując.
     * Waży 20 plus 1 za każde 60 zwróconych świec.
     */
    public CandleEntry[] candleSnapshot(String baseUrl, String coin, String interval,
                                        long startTimeMs, long endTimeMs) {
        return post(baseUrl, "candleSnapshot",
                Map.of("type", "candleSnapshot",
                        "req", Map.of("coin", coin, "interval", interval,
                                "startTime", startTimeMs, "endTime", endTimeMs)),
                CandleEntry[].class);
    }

    /** Słownik rynków spot — jedyne, po co go czytamy, to zamiana {@code "@107"} na tickera. */
    public SpotMeta spotMeta(String baseUrl) {
        return post(baseUrl, "spotMeta", Map.of("type", "spotMeta"), SpotMeta.class);
    }

    /** Rynki perp z numerami i dokładnością — numer rynku to indeks na liście. Waży 20. */
    public PerpMeta perpMeta(String baseUrl) {
        return post(baseUrl, "meta", Map.of("type", "meta"), PerpMeta.class);
    }

    /** Środek księgi (mid) każdego rynku perp i spot, {@code coin → cena} jako napis dziesiętny. Waży 2. */
    @SuppressWarnings("unchecked")
    public Map<String, String> allMids(String baseUrl) {
        return post(baseUrl, "allMids", Map.of("type", "allMids"), Map.class);
    }

    private <T> T post(String baseUrl, String type, String address, Class<T> responseType) {
        return post(baseUrl, type, Map.of("type", type, "user", address), responseType);
    }

    private <T> T post(String baseUrl, String type, Map<String, Object> body,
                       Class<T> responseType) {
        T response;
        try {
            response = restClient.post()
                    .uri(baseUrl + INFO_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, clientResponse) -> {
                        throw new HyperliquidException("Hyperliquid answered HTTP "
                                + clientResponse.getStatusCode().value() + " for " + type);
                    })
                    .body(responseType);
        } catch (RestClientException e) {
            throw new HyperliquidException(
                    "Hyperliquid is unreachable for " + type + ": " + e.getMessage(), e);
        }
        if (response == null) {
            throw new HyperliquidException("Hyperliquid returned an empty body for " + type);
        }
        return response;
    }
}
