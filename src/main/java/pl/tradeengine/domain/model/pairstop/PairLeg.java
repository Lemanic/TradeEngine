package pl.tradeengine.domain.model.pairstop;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Jedna otwarta pozycja perp na subkoncie, tak jak podaje ją giełda.
 *
 * <p>{@code size} ma znak: dodatni to long, ujemny to short ({@code szi} z Hyperliquid). Rozmiar i
 * {@code entryPrice} są w jednostkach giełdy — dla rynków wycenianych za 1000 sztuk ({@code kPEPE})
 * to tysiące, nie sztuki — więc wynik liczy się z ceną w tych samych jednostkach.
 *
 * <p>{@code exchangePnl} to niezrealizowany wynik policzony przez giełdę (po cenie mark, z chwili
 * odczytu) — tylko do porównania w {@code /sl}; stop liczy własny wynik z ceny ostatniej transakcji.
 * {@code null}, gdy giełda go nie podała.
 */
public record PairLeg(String coin, BigDecimal size, BigDecimal entryPrice, BigDecimal exchangePnl) {

    public PairLeg {
        Objects.requireNonNull(coin, "coin");
        Objects.requireNonNull(size, "size");
        Objects.requireNonNull(entryPrice, "entryPrice");
    }

    public PairLeg(String coin, BigDecimal size, BigDecimal entryPrice) {
        this(coin, size, entryPrice, null);
    }

    public boolean isOpen() {
        return size.signum() != 0;
    }

    public boolean isLong() {
        return size.signum() > 0;
    }

    /** Niezrealizowany wynik w $ przy cenie {@code price} (jednostki giełdy), bez fundingu i prowizji. */
    public BigDecimal pnlAt(BigDecimal price) {
        return size.multiply(price.subtract(entryPrice));
    }
}
