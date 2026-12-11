package pl.tradeengine.domain.model.pricealert;

import pl.tradeengine.domain.model.Symbol;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Aktywny alert cenowy: powiadom, gdy cena {@code symbol} dojdzie do {@code target} z kierunku
 * {@code direction}. Jednorazowy — po odpaleniu przestaje być aktywny.
 *
 * <p>{@code symbol} to nazwa rynku w aplikacji (jak w {@code market-data.hyperliquid.markets}),
 * a ceny są za jedną sztukę tokena, tak jak w świecach — {@code kPEPE} też.
 * {@code referencePrice} to cena z chwili utworzenia, tylko do wiadomości.
 */
public record PriceAlert(
        long id,
        Symbol symbol,
        BigDecimal target,
        PriceAlertDirection direction,
        String note,
        BigDecimal referencePrice,
        Instant createdAt
) {

    public PriceAlert {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(note, "note");
        Objects.requireNonNull(referencePrice, "referencePrice");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
