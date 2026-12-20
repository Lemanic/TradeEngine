package pl.tradeengine.adapter.outbound.hyperliquid;

import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.AssetPosition;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.ClearinghouseState;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.Position;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.port.pairstop.PairPositionSource;

import java.util.List;

/**
 * Pozycje subkonta z publicznego {@code clearinghouseState} — bez klucza, adres w treści zapytania.
 * Waży 2 w limicie 1200/min: odczyt co 5 s to 24 na minutę, obok 900 zarezerwowanych dla świec.
 *
 * <p>Tylko główna giełda perpów: rynki HIP-3 ({@code xyz:…}) wymagają parametru {@code dex} i nie są
 * tu czytane — na subkoncie z parą ETH/BTC ich nie ma.
 *
 * <p>Adres subkonta nie trafia do komunikatów błędów: wiąże właściciela z kontem na łańcuchu.
 */
public class HyperliquidPairPositionSource implements PairPositionSource {

    private final HyperliquidClient client;
    private final String baseUrl;
    private final String address;

    public HyperliquidPairPositionSource(HyperliquidClient client, String baseUrl, String address) {
        this.client = client;
        this.baseUrl = baseUrl;
        this.address = address;
    }

    @Override
    public List<PairLeg> positions() {
        if (address == null || address.isBlank()) {
            throw new IllegalStateException("Brak adresu subkonta (PAIR_STOP_ADDRESS)");
        }
        ClearinghouseState state = client.perpState(baseUrl, address);
        if (state.assetPositions() == null) {
            throw new HyperliquidException("clearinghouseState bez assetPositions");
        }
        return state.assetPositions().stream()
                .map(AssetPosition::position)
                .map(HyperliquidPairPositionSource::toLeg)
                .toList();
    }

    private static PairLeg toLeg(Position position) {
        if (position == null || position.coin() == null || position.szi() == null || position.entryPx() == null) {
            // Niepełna pozycja to nie „brak pozycji” — lepiej nie wiedzieć nic niż policzyć zły wynik.
            throw new HyperliquidException("clearinghouseState z niepelna pozycja: " + position);
        }
        return new PairLeg(position.coin(), position.szi(), position.entryPx(), position.unrealizedPnl());
    }
}
