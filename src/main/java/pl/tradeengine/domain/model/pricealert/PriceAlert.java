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
 *
 * <p>{@code quote} ustawione = alert na ratio dwóch rynków: wszystkie „ceny” to wtedy cena
 * {@code symbol} podzielona przez cenę {@code quote} (TAO/BTC). {@code null} = zwykły alert na cenę.
 */
public record PriceAlert(
        long id,
        Symbol symbol,
        Symbol quote,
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
        if (symbol.equals(quote)) {
            throw new IllegalArgumentException("ratio rynku do samego siebie: " + symbol.code());
        }
    }

    /** Zwykły alert na cenę jednego rynku. */
    public PriceAlert(long id, Symbol symbol, BigDecimal target, PriceAlertDirection direction, String note,
                      BigDecimal referencePrice, Instant createdAt) {
        this(id, symbol, null, target, direction, note, referencePrice, createdAt);
    }

    public boolean isRatio() {
        return quote != null;
    }

    /** Czy cena tego rynku wchodzi do alertu — jako jedyna albo jako jedna z nóg ratio. */
    public boolean involves(Symbol market) {
        return symbol.equals(market) || market.equals(quote);
    }
}
