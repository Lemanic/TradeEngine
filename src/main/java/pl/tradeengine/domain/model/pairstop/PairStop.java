package pl.tradeengine.domain.model.pairstop;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Aktywny stop pary: poziom łącznego wyniku obu nóg w $, przy którym para ma zostać zamknięta.
 * Poziom ma znak — ujemny to stop na stracie, dodatni stop w zysku (np. break-even po ruchu).
 * Wyzwolenie: wynik ≤ poziom.
 *
 * <p>{@code longCoin} i {@code shortCoin} to coiny Hyperliquid zapamiętane przy zakładaniu; stop
 * liczy wynik tylko z nich, nawet gdy na subkoncie pojawi się trzecia pozycja.
 */
public record PairStop(long id, BigDecimal level, String longCoin, String shortCoin, Instant createdAt) {

    public PairStop {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(longCoin, "longCoin");
        Objects.requireNonNull(shortCoin, "shortCoin");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public PairStop withLevel(BigDecimal newLevel) {
        return new PairStop(id, newLevel, longCoin, shortCoin, createdAt);
    }

    public boolean covers(String coin) {
        return longCoin.equals(coin) || shortCoin.equals(coin);
    }
}
