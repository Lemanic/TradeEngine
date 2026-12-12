package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.CandleBuckets;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds higher-timeframe candles from lower ones, buckets aligned like TradingView's crypto charts
 * ({@link CandleBuckets}). A bucket with missing candles inside is still built — the chart does the
 * same — but the last one is dropped unless its final candle is there, because it is still forming.
 */
public final class CandleResampler {

    private CandleResampler() {
    }

    /** {@code candles} sorted by open time, all shorter than {@code target}. */
    public static List<PriceCandle> resample(List<PriceCandle> candles, Timeframe target) {
        List<PriceCandle> out = new ArrayList<>();
        Instant bucket = null;
        PriceCandle first = null;
        PriceCandle last = null;
        BigDecimal high = null;
        BigDecimal low = null;
        for (PriceCandle c : candles) {
            Instant b = CandleBuckets.bucketStart(target, c.openTime().toInstant());
            if (!b.equals(bucket)) {
                if (bucket != null) {
                    out.add(build(target, bucket, first, last, high, low));
                }
                bucket = b;
                first = c;
                high = c.high();
                low = c.low();
            }
            last = c;
            high = high.max(c.high());
            low = low.min(c.low());
        }
        if (bucket != null && !last.closeTime().toInstant().isBefore(bucket.plus(target.getDuration()))) {
            out.add(build(target, bucket, first, last, high, low));
        }
        return out;
    }

    private static PriceCandle build(Timeframe target, Instant bucket, PriceCandle first, PriceCandle last,
                                     BigDecimal high, BigDecimal low) {
        ZonedDateTime open = bucket.atZone(ZoneOffset.UTC);
        return new PriceCandle(first.symbol(), target, open, open.plus(target.getDuration()),
                first.open(), high, low, last.close());
    }
}
