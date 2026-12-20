package pl.tradeengine.domain.model.pairstop;

import java.math.BigDecimal;

/**
 * Jedna noga zamknięta (w całości albo w części) zleceniem giełdy.
 *
 * @param size         ile zamknięto, bez znaku, w jednostkach giełdy
 * @param averagePrice średnia cena wykonania
 * @param pnl          zrealizowany wynik tej części: {@code ±size·(averagePrice − entryPrice)}, bez prowizji
 */
public record ClosedLeg(String coin, BigDecimal size, BigDecimal averagePrice, BigDecimal pnl) {
}
