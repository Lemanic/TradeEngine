package pl.tradeengine.domain.port.pricealert;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.StoredPriceAlert;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Alerty cenowe. Odpalone i anulowane zostają w tabeli jako historia, ale nie wracają z
 * {@link #findActive()}.
 */
public interface PriceAlertRepository {

    /**
     * Zapisuje nowy, aktywny alert i oddaje go z nadanym numerem.
     *
     * @param quote drugi rynek przy alercie na ratio {@code symbol/quote}; {@code null} = zwykły alert na cenę
     */
    PriceAlert create(Symbol symbol, Symbol quote, BigDecimal target, PriceAlertDirection direction, String note,
                      BigDecimal referencePrice, Instant createdAt);

    /** Aktywne alerty w kolejności numerów. */
    List<PriceAlert> findActive();

    /** Alert w dowolnym stanie; puste, gdy takiego numeru nie było. */
    Optional<StoredPriceAlert> findById(long id);

    /** Oznacza alert jako odpalony: {@code price} to cena, która dotknęła poziomu. */
    void markTriggered(long id, Instant triggeredAt, BigDecimal price);

    /** Oznacza alert jako anulowany przez użytkownika. */
    void markCancelled(long id, Instant cancelledAt);
}
