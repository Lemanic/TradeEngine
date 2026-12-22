package pl.tradeengine.application.service.pricealert;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;
import pl.tradeengine.domain.model.pricealert.StoredPriceAlert;
import pl.tradeengine.domain.port.pricealert.PriceAlertRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Alerty w pamięci; zapamiętuje odpalenia, żeby test mógł sprawdzić, co trafiło do „bazy”. */
public class InMemoryPriceAlertRepository implements PriceAlertRepository {

    public record Triggered(long id, Instant at, BigDecimal price) {
    }

    private final Map<Long, PriceAlert> active = new LinkedHashMap<>();
    private final Map<Long, StoredPriceAlert> closed = new LinkedHashMap<>();
    private final List<Triggered> triggered = new ArrayList<>();
    private long nextId = 1;
    private boolean failMarking;

    @Override
    public PriceAlert create(Symbol symbol, Symbol quote, BigDecimal target, PriceAlertDirection direction, String note,
                             BigDecimal referencePrice, Instant createdAt) {
        PriceAlert alert = new PriceAlert(nextId++, symbol, quote, target, direction, note, referencePrice, createdAt);
        active.put(alert.id(), alert);
        return alert;
    }

    @Override
    public List<PriceAlert> findActive() {
        return List.copyOf(active.values());
    }

    @Override
    public void markTriggered(long id, Instant triggeredAt, BigDecimal price) {
        if (failMarking) {
            throw new IllegalStateException("baza niedostepna");
        }
        PriceAlert alert = active.remove(id);
        closed.put(id, new StoredPriceAlert(alert, PriceAlertStatus.TRIGGERED, triggeredAt));
        triggered.add(new Triggered(id, triggeredAt, price));
    }

    @Override
    public Optional<StoredPriceAlert> findById(long id) {
        PriceAlert alert = active.get(id);
        if (alert != null) {
            return Optional.of(new StoredPriceAlert(alert, PriceAlertStatus.ACTIVE, null));
        }
        return Optional.ofNullable(closed.get(id));
    }

    @Override
    public void markCancelled(long id, Instant cancelledAt) {
        PriceAlert alert = active.remove(id);
        if (alert == null) {
            throw new IllegalStateException("Brak aktywnego alertu #" + id);
        }
        closed.put(id, new StoredPriceAlert(alert, PriceAlertStatus.CANCELLED, cancelledAt));
    }

    public List<Triggered> triggered() {
        return List.copyOf(triggered);
    }

    public void failMarking() {
        failMarking = true;
    }
}
