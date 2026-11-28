package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Składa zamknięte świece jednego rynku w świece wyższych interwałów. Jeden obiekt na rynek i na
 * interwał źródłowy: z M5 powstaje M15…D1, z D1 — D2, D3 i W1.
 *
 * <p>Złożone świece są identyczne z natywnymi Hyperliquid — sprawdzone 2026-11-28 na BTC,
 * {@code xyz:XYZ100} i {@code kFLOKI} (415 H1, 103 H4, 16 D1, zero różnic) — pod warunkiem, że
 * żadnej świecy źródłowej nie brakuje. Dlatego każda wydana świeca mówi, czy była pełna:
 * niepełnej nie wolno użyć jako prawdy, trzeba ją zastąpić natywną.
 *
 * <p>Nie jest bezpieczny wątkowo — wywołujący trzyma po jednym na rynek i karmi go z jednego
 * wątku.
 */
public final class CandleAggregator {

    private final Symbol symbol;
    private final Timeframe source;
    private final List<Timeframe> targets;
    private final Map<Timeframe, Bucket> open = new EnumMap<>(Timeframe.class);
    private Instant lastSourceOpen;

    public CandleAggregator(Symbol symbol, Timeframe source, Collection<Timeframe> targets) {
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.source = Objects.requireNonNull(source, "source");
        this.targets = List.copyOf(targets);
        for (Timeframe target : this.targets) {
            long ratio = target.getDuration().toMillis() / source.getDuration().toMillis();
            boolean divides = target.getDuration().toMillis() % source.getDuration().toMillis() == 0;
            if (!divides || ratio < 2) {
                throw new IllegalArgumentException(target + " nie składa się z pełnych świec " + source);
            }
            // Początek każdej świecy celu musi być początkiem świecy źródła, inaczej świeca
            // źródłowa leżałaby na granicy dwóch świec celu. Spełnione dla wszystkich par, których
            // używamy (W1 od poniedziałku to wielokrotność D1 i M5), ale pilnowane tutaj.
            Instant firstTargetStart = CandleBuckets.bucketStart(target, Instant.EPOCH.plus(target.getDuration()));
            if (!CandleBuckets.isBucketStart(source, firstTargetStart)) {
                throw new IllegalArgumentException(target + " nie jest wyrównany do świec " + source);
            }
        }
    }

    /**
     * Dokłada jedną zamkniętą świecę źródłową i zwraca świece wyższych interwałów, które się nią
     * domknęły.
     *
     * <p>Świece muszą przychodzić w kolejności czasu. Świeca nie późniejsza niż ostatnio przyjęta
     * jest ignorowana — uzupełnianie dziur i restart mogą podać tę samą świecę drugi raz.
     *
     * <p>Świeca celu wychodzi w dwóch sytuacjach: gdy przyszła jej ostatnia świeca źródłowa (pełna,
     * jeśli nic po drodze nie zginęło), albo gdy przyszła świeca należąca już do następnej, bo
     * ostatnia źródłowa zginęła — wtedy zawsze jako niepełna.
     */
    public List<AggregatedCandle> add(Candle candle) {
        if (candle.timeframe() != source) {
            throw new IllegalArgumentException("oczekiwano " + source + ", przyszło " + candle.timeframe());
        }
        if (!candle.symbol().equals(symbol)) {
            throw new IllegalArgumentException("oczekiwano " + symbol.code() + ", przyszło " + candle.symbol().code());
        }
        if (lastSourceOpen != null && !candle.openTime().isAfter(lastSourceOpen)) {
            return List.of();
        }
        lastSourceOpen = candle.openTime();

        List<AggregatedCandle> closed = new ArrayList<>();
        for (Timeframe target : targets) {
            Instant start = CandleBuckets.bucketStart(target, candle.openTime());
            Bucket bucket = open.get(target);
            if (bucket != null && !bucket.start.equals(start)) {
                closed.add(bucket.finish(false));
                bucket = null;
            }
            if (bucket == null) {
                bucket = new Bucket(target, start);
                open.put(target, bucket);
            }
            bucket.add(candle);
            if (candle.closeTime().equals(start.plus(target.getDuration()))) {
                closed.add(bucket.finish(bucket.count == expectedCount(target)));
                open.remove(target);
            }
        }
        return closed;
    }

    private long expectedCount(Timeframe target) {
        return target.getDuration().toMillis() / source.getDuration().toMillis();
    }

    /** Świeca wyższego interwału i informacja, czy złożono ją ze wszystkich świec źródłowych. */
    public record AggregatedCandle(Candle candle, boolean complete) {
    }

    private final class Bucket {
        private final Timeframe timeframe;
        private final Instant start;
        private BigDecimal open;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal close;
        private BigDecimal volume = BigDecimal.ZERO;
        private boolean startsAtBucketOpen;
        private long count;

        private Bucket(Timeframe timeframe, Instant start) {
            this.timeframe = timeframe;
            this.start = start;
        }

        private void add(Candle candle) {
            if (count == 0) {
                open = candle.open();
                high = candle.high();
                low = candle.low();
                startsAtBucketOpen = candle.openTime().equals(start);
            } else {
                high = high.max(candle.high());
                low = low.min(candle.low());
            }
            close = candle.close();
            volume = volume.add(candle.volume());
            count++;
        }

        private AggregatedCandle finish(boolean allPresent) {
            return new AggregatedCandle(
                    new Candle(symbol, timeframe, start, open, high, low, close, volume),
                    allPresent && startsAtBucketOpen);
        }
    }
}
