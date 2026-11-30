package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Timeframe;

import java.time.Duration;
import java.time.Instant;

/**
 * Gdzie zaczyna się świeca danego interwału. Jedno miejsce na tę regułę, bo od niej zależy, czy
 * świeca złożona w aplikacji pokrywa się z tą na wykresie.
 *
 * <p>Wszystko jest wyrównane do UTC, licząc od początku epoki — z jednym wyjątkiem:
 * <ul>
 *     <li>M1…D1 — tak samo jak u Hyperliquid i na TradingView dla krypto: H8 zaczyna się o 00, 08
 *     i 16 UTC, D1 o północy UTC;</li>
 *     <li>D2, D3 — co 2 albo 3 dni od 1970-01-01. Natywne {@code 3d} Hyperliquid jest wyrównane
 *     identycznie (sprawdzone 2026-11-28: świece startują 21, 24 i 27.11). Jak kotwiczy je
 *     TradingView — niesprawdzone;</li>
 *     <li><b>W1 — od poniedziałku</b>, jak na TradingView. 1970-01-01 był czwartkiem i od niego
 *     liczy swoje {@code 1w} Hyperliquid, dlatego tygodniówki stamtąd nie bierzemy.</li>
 * </ul>
 */
public final class CandleBuckets {

    /** 1970-01-05, pierwszy poniedziałek epoki. */
    private static final long MONDAY_OFFSET_MS = Duration.ofDays(4).toMillis();

    private CandleBuckets() {
    }

    /** Otwarcie świecy {@code timeframe}, do której należy chwila {@code time}. */
    public static Instant bucketStart(Timeframe timeframe, Instant time) {
        long length = timeframe.getDuration().toMillis();
        long offset = timeframe == Timeframe.W1 ? MONDAY_OFFSET_MS : 0;
        return Instant.ofEpochMilli(Math.floorDiv(time.toEpochMilli() - offset, length) * length + offset);
    }

    /** Czy {@code time} jest dokładnie otwarciem jakiejś świecy {@code timeframe}. */
    public static boolean isBucketStart(Timeframe timeframe, Instant time) {
        return bucketStart(timeframe, time).equals(time);
    }
}
