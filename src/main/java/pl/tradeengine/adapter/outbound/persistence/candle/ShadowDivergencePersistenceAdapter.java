package pl.tradeengine.adapter.outbound.persistence.candle;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Repository
public class ShadowDivergencePersistenceAdapter implements ShadowDivergenceRepository {

    private final JpaShadowDivergenceRepository jpaRepository;

    public ShadowDivergencePersistenceAdapter(JpaShadowDivergenceRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public ShadowDivergence save(ShadowDivergence divergence) {
        return jpaRepository.findBySymbolAndTimeframeAndDirectionAndCandleCloseTime(divergence.symbol().code(),
                        divergence.timeframe(), divergence.direction(), utc(divergence.candleCloseTime()))
                .map(ShadowDivergencePersistenceAdapter::toDomain)
                .orElseGet(() -> toDomain(jpaRepository.save(toEntity(divergence))));
    }

    @Override
    public List<ShadowDivergence> findByDirectionSince(Symbol symbol, Timeframe timeframe, Direction direction,
                                                       Instant since) {
        return jpaRepository.findBySymbolAndTimeframeAndDirectionAndCandleCloseTimeAfterOrderByCandleCloseTimeAsc(
                        symbol.code(), timeframe, direction, utc(since))
                .stream()
                .map(ShadowDivergencePersistenceAdapter::toDomain)
                .toList();
    }

    private static ShadowDivergenceEntity toEntity(ShadowDivergence d) {
        ShadowDivergenceEntity entity = new ShadowDivergenceEntity();
        entity.setSymbol(d.symbol().code());
        entity.setTimeframe(d.timeframe());
        entity.setDirection(d.direction());
        entity.setCandleCloseTime(utc(d.candleCloseTime()));
        entity.setPivotOpenTime(utc(d.pivotOpenTime()));
        entity.setOscPivot(d.oscPivot());
        entity.setOscPrevious(d.oscPrevious());
        entity.setPricePivot(d.pricePivot());
        entity.setPricePrevious(d.pricePrevious());
        entity.setDetectedAt(utc(d.detectedAt()));
        return entity;
    }

    private static ShadowDivergence toDomain(ShadowDivergenceEntity e) {
        return new ShadowDivergence(e.getId(), new Symbol(e.getSymbol()), e.getTimeframe(), e.getDirection(),
                e.getCandleCloseTime().toInstant(), e.getPivotOpenTime().toInstant(), e.getOscPivot(),
                e.getOscPrevious(), e.getPricePivot(), e.getPricePrevious(), e.getDetectedAt().toInstant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
