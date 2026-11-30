package pl.tradeengine.application.service.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.candle.CandleRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

/** Ta sama semantyka co adapter JPA: klucz (symbol, timeframe, openTime), drugi zapis nadpisuje. */
public class InMemoryCandleRepository implements CandleRepository {

    private final Map<String, NavigableMap<Instant, Candle>> series = new HashMap<>();
    final List<String> writes = new ArrayList<>();

    private NavigableMap<Instant, Candle> of(Symbol symbol, Timeframe tf) {
        return series.computeIfAbsent(symbol.code() + "|" + tf, k -> new TreeMap<>());
    }

    @Override
    public void saveAll(List<Candle> candles) {
        for (Candle c : candles) {
            of(c.symbol(), c.timeframe()).put(c.openTime(), c);
            writes.add(c.timeframe() + "@" + c.openTime());
        }
    }

    @Override
    public Optional<Instant> latestOpenTime(Symbol symbol, Timeframe timeframe) {
        NavigableMap<Instant, Candle> map = of(symbol, timeframe);
        return map.isEmpty() ? Optional.empty() : Optional.of(map.lastKey());
    }

    @Override
    public Optional<Instant> earliestOpenTime(Symbol symbol, Timeframe timeframe) {
        NavigableMap<Instant, Candle> map = of(symbol, timeframe);
        return map.isEmpty() ? Optional.empty() : Optional.of(map.firstKey());
    }

    @Override
    public List<Candle> findFrom(Symbol symbol, Timeframe timeframe, Instant from) {
        return new ArrayList<>(of(symbol, timeframe).tailMap(from, true).values());
    }

    @Override
    public int deleteOlderThan(Timeframe timeframe, Instant cutoff) {
        int deleted = 0;
        for (Map.Entry<String, NavigableMap<Instant, Candle>> entry : series.entrySet()) {
            if (entry.getKey().endsWith("|" + timeframe)) {
                NavigableMap<Instant, Candle> head = entry.getValue().headMap(cutoff, false);
                deleted += head.size();
                head.clear();
            }
        }
        return deleted;
    }

    public List<Candle> all(Symbol symbol, Timeframe tf) {
        return new ArrayList<>(of(symbol, tf).values());
    }
}
