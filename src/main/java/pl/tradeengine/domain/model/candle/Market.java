package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Symbol;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Rynek, z którego zbieramy świece: jak nazywa go źródło i pod jaką nazwą żyje w aplikacji.
 *
 * <p>{@code symbol} musi być nazwą, pod którą sygnały przychodzą dziś z TradingView
 * ({@code syminfo.ticker}, np. {@code TAOUSDT}) — wyciszenia i historia dywergencji są zapisane
 * po nazwie i porównywane dokładnie.
 *
 * <p>{@code priceMultiplier} przelicza cenę źródła na jedną sztukę: {@code kPEPE} na Hyperliquid
 * kosztuje tyle, co 1000 PEPE, więc mnożnik to {@code 0.001}. Dla zwykłych rynków {@code 1}.
 */
public record Market(String coin, Symbol symbol, BigDecimal priceMultiplier) {

    public Market {
        Objects.requireNonNull(coin, "coin");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(priceMultiplier, "priceMultiplier");
        if (coin.isBlank() || symbol.code() == null || symbol.code().isBlank()) {
            throw new IllegalArgumentException("pusty coin albo symbol");
        }
        if (priceMultiplier.signum() <= 0) {
            throw new IllegalArgumentException("mnożnik ceny musi być dodatni: " + coin);
        }
    }
}
