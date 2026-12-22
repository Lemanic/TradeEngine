package pl.tradeengine.adapter.outbound.persistence.pricealert;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;
import pl.tradeengine.domain.model.pricealert.StoredPriceAlert;
import pl.tradeengine.domain.port.pricealert.PriceAlertRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class PriceAlertPersistenceAdapter implements PriceAlertRepository {

    private final JpaPriceAlertRepository jpaRepository;

    public PriceAlertPersistenceAdapter(JpaPriceAlertRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public PriceAlert create(Symbol symbol, Symbol quote, BigDecimal target, PriceAlertDirection direction, String note,
                             BigDecimal referencePrice, Instant createdAt) {
        PriceAlertEntity entity = new PriceAlertEntity();
        entity.setSymbol(symbol.code());
        entity.setQuoteSymbol(quote == null ? null : quote.code());
        entity.setTargetPrice(target);
        entity.setDirection(direction);
        entity.setNote(note);
        entity.setReferencePrice(referencePrice);
        entity.setCreatedAt(createdAt.atOffset(ZoneOffset.UTC));
        entity.setStatus(PriceAlertStatus.ACTIVE);
        return toDomain(jpaRepository.save(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PriceAlert> findActive() {
        return jpaRepository.findByStatusOrderByIdAsc(PriceAlertStatus.ACTIVE).stream()
                .map(PriceAlertPersistenceAdapter::toDomain)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StoredPriceAlert> findById(long id) {
        return jpaRepository.findById(id).map(entity -> {
            OffsetDateTime closedAt = switch (entity.getStatus()) {
                case ACTIVE -> null;
                case TRIGGERED -> entity.getTriggeredAt();
                case CANCELLED -> entity.getCancelledAt();
            };
            return new StoredPriceAlert(toDomain(entity), entity.getStatus(),
                    closedAt == null ? null : closedAt.toInstant());
        });
    }

    @Override
    @Transactional
    public void markTriggered(long id, Instant triggeredAt, BigDecimal price) {
        PriceAlertEntity entity = require(id);
        entity.setStatus(PriceAlertStatus.TRIGGERED);
        entity.setTriggeredAt(triggeredAt.atOffset(ZoneOffset.UTC));
        entity.setTriggerPrice(price);
    }

    @Override
    @Transactional
    public void markCancelled(long id, Instant cancelledAt) {
        PriceAlertEntity entity = require(id);
        entity.setStatus(PriceAlertStatus.CANCELLED);
        entity.setCancelledAt(cancelledAt.atOffset(ZoneOffset.UTC));
    }

    private PriceAlertEntity require(long id) {
        return jpaRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Brak alertu cenowego #" + id));
    }

    private static PriceAlert toDomain(PriceAlertEntity entity) {
        return new PriceAlert(entity.getId(), new Symbol(entity.getSymbol()),
                entity.getQuoteSymbol() == null ? null : new Symbol(entity.getQuoteSymbol()),
                entity.getTargetPrice(), entity.getDirection(), entity.getNote(), entity.getReferencePrice(),
                entity.getCreatedAt().toInstant());
    }
}
