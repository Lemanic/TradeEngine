package pl.tradeengine.adapter.outbound.persistence.candle;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import pl.tradeengine.domain.model.Timeframe;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface JpaMarketCandleRepository extends JpaRepository<MarketCandleEntity, MarketCandleEntity.Key> {

    Optional<MarketCandleEntity> findTopBySymbolAndTimeframeOrderByOpenTimeDesc(String symbol, Timeframe timeframe);

    Optional<MarketCandleEntity> findTopBySymbolAndTimeframeOrderByOpenTimeAsc(String symbol, Timeframe timeframe);

    List<MarketCandleEntity> findBySymbolAndTimeframeAndOpenTimeGreaterThanEqualOrderByOpenTimeAsc(
            String symbol, Timeframe timeframe, OffsetDateTime from);

    List<MarketCandleEntity> findBySymbolAndTimeframeAndOpenTimeBetween(
            String symbol, Timeframe timeframe, OffsetDateTime from, OffsetDateTime to);

    /** Hurtem, jednym DELETE — bez wczytywania wierszy, których przy M5 jest kilkaset tysięcy. */
    @Modifying
    @Query("delete from MarketCandleEntity c where c.timeframe = :timeframe and c.openTime < :cutoff")
    int deleteOlderThan(@Param("timeframe") Timeframe timeframe, @Param("cutoff") OffsetDateTime cutoff);
}
