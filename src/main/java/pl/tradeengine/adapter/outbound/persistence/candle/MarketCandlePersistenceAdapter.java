package pl.tradeengine.adapter.outbound.persistence.candle;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.candle.CandleRepository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Upsert zrobiony przenośnie: jedno zapytanie o istniejące klucze w zakresie partii, potem
 * aktualizacja tych, które są, i INSERT pozostałych. {@code ON CONFLICT} z Postgresa nie działa
 * w H2 (dev i testy), a {@code MERGE} różni się składnią między nimi i wersjami Postgresa.
 */
@Repository
public class MarketCandlePersistenceAdapter implements CandleRepository {

    private final JpaMarketCandleRepository jpaRepository;

    public MarketCandlePersistenceAdapter(JpaMarketCandleRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public void saveAll(List<Candle> candles) {
        Map<String, List<Candle>> bySeries = new LinkedHashMap<>();
        for (Candle candle : candles) {
            bySeries.computeIfAbsent(candle.symbol().code() + "|" + candle.timeframe(), key -> new ArrayList<>())
                    .add(candle);
        }
        for (List<Candle> series : bySeries.values()) {
            saveSeries(series);
        }
    }

    private void saveSeries(List<Candle> series) {
        Candle first = series.get(0);
        Instant from = series.stream().map(Candle::openTime).min(Comparator.naturalOrder()).orElseThrow();
        Instant to = series.stream().map(Candle::openTime).max(Comparator.naturalOrder()).orElseThrow();

        Map<Instant, MarketCandleEntity> existing = new HashMap<>();
        for (MarketCandleEntity entity : jpaRepository.findBySymbolAndTimeframeAndOpenTimeBetween(
                first.symbol().code(), first.timeframe(), utc(from), utc(to))) {
            existing.put(entity.getOpenTime().toInstant(), entity);
        }

        List<MarketCandleEntity> toSave = new ArrayList<>();
        for (Candle candle : series) {
            MarketCandleEntity entity = existing.get(candle.openTime());
            if (entity == null) {
                entity = new MarketCandleEntity();
                entity.setSymbol(candle.symbol().code());
                entity.setTimeframe(candle.timeframe());
                entity.setOpenTime(utc(candle.openTime()));
                existing.put(candle.openTime(), entity);
            }
            entity.setOpen(candle.open());
            entity.setHigh(candle.high());
            entity.setLow(candle.low());
            entity.setClose(candle.close());
            entity.setVolume(candle.volume());
            toSave.add(entity);
        }
        jpaRepository.saveAll(toSave);
    }

    @Override
    public Optional<Instant> latestOpenTime(Symbol symbol, Timeframe timeframe) {
        return jpaRepository.findTopBySymbolAndTimeframeOrderByOpenTimeDesc(symbol.code(), timeframe)
                .map(entity -> entity.getOpenTime().toInstant());
    }

    @Override
    public Optional<Instant> earliestOpenTime(Symbol symbol, Timeframe timeframe) {
        return jpaRepository.findTopBySymbolAndTimeframeOrderByOpenTimeAsc(symbol.code(), timeframe)
                .map(entity -> entity.getOpenTime().toInstant());
    }

    @Override
    public List<Candle> findFrom(Symbol symbol, Timeframe timeframe, Instant from) {
        return jpaRepository.findBySymbolAndTimeframeAndOpenTimeGreaterThanEqualOrderByOpenTimeAsc(
                        symbol.code(), timeframe, utc(from))
                .stream()
                .map(MarketCandlePersistenceAdapter::toDomain)
                .toList();
    }

    @Override
    @Transactional
    public int deleteOlderThan(Timeframe timeframe, Instant cutoff) {
        return jpaRepository.deleteOlderThan(timeframe, utc(cutoff));
    }

    private static Candle toDomain(MarketCandleEntity entity) {
        return new Candle(new Symbol(entity.getSymbol()), entity.getTimeframe(), entity.getOpenTime().toInstant(),
                entity.getOpen(), entity.getHigh(), entity.getLow(), entity.getClose(), entity.getVolume());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
