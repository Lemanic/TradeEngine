package pl.tradeengine.adapter.outbound.persistence.candle;

import org.springframework.data.jpa.repository.JpaRepository;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Timeframe;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface JpaShadowDivergenceRepository extends JpaRepository<ShadowDivergenceEntity, Long> {

    Optional<ShadowDivergenceEntity> findBySymbolAndTimeframeAndDirectionAndCandleCloseTime(
            String symbol, Timeframe timeframe, Direction direction, OffsetDateTime candleCloseTime);

    List<ShadowDivergenceEntity> findBySymbolAndTimeframeAndDirectionAndCandleCloseTimeAfterOrderByCandleCloseTimeAsc(
            String symbol, Timeframe timeframe, Direction direction, OffsetDateTime since);
}
