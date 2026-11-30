package pl.tradeengine.domain.model.candle;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Timeframe;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class CandleBucketsTest {

    private static Instant at(String iso) {
        return Instant.parse(iso);
    }

    @Test
    void shouldAlignIntradayTimeframesToUtc() {
        Instant t = at("2026-11-28T13:47:12Z");

        assertThat(CandleBuckets.bucketStart(Timeframe.M5, t)).isEqualTo(at("2026-11-28T13:45:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.M15, t)).isEqualTo(at("2026-11-28T13:45:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.M30, t)).isEqualTo(at("2026-11-28T13:30:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H1, t)).isEqualTo(at("2026-11-28T13:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H2, t)).isEqualTo(at("2026-11-28T12:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H4, t)).isEqualTo(at("2026-11-28T12:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H12, t)).isEqualTo(at("2026-11-28T12:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.D1, t)).isEqualTo(at("2026-11-28T00:00:00Z"));
    }

    @Test
    void shouldStartH8At00_08And16Utc() {
        assertThat(CandleBuckets.bucketStart(Timeframe.H8, at("2026-11-28T07:59:59Z"))).isEqualTo(at("2026-11-28T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H8, at("2026-11-28T08:00:00Z"))).isEqualTo(at("2026-11-28T08:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.H8, at("2026-11-28T23:59:59Z"))).isEqualTo(at("2026-11-28T16:00:00Z"));
    }

    @Test
    void shouldStartTheWeekOnMonday_notOnTheEpochThursday() {
        // Hyperliquid liczy 1w od czwartku (1970-01-01). Tu ma byc poniedzialek, jak na TV.
        Instant thursday = at("2026-11-26T10:00:00Z");
        Instant sundayNight = at("2026-11-29T23:59:59Z");
        Instant monday = at("2026-11-30T00:00:00Z");

        assertThat(CandleBuckets.bucketStart(Timeframe.W1, thursday)).isEqualTo(at("2026-11-23T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.W1, sundayNight)).isEqualTo(at("2026-11-23T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.W1, monday)).isEqualTo(monday);
        assertThat(CandleBuckets.bucketStart(Timeframe.W1, thursday).atZone(ZoneOffset.UTC).getDayOfWeek())
                .isEqualTo(DayOfWeek.MONDAY);
    }

    @Test
    void shouldStartD3OnTheSameDaysAsTheNativeHyperliquidThreeDayCandle() {
        // Natywne 3d z HL zaczyna sie 2026-11-21, 11-24 i 11-27 (sprawdzone na zywym API).
        assertThat(CandleBuckets.bucketStart(Timeframe.D3, at("2026-11-23T18:00:00Z"))).isEqualTo(at("2026-11-21T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.D3, at("2026-11-24T00:00:00Z"))).isEqualTo(at("2026-11-24T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.D3, at("2026-11-28T12:00:00Z"))).isEqualTo(at("2026-11-27T00:00:00Z"));
    }

    @Test
    void shouldStartD2OnEvenEpochDays() {
        // 2026-11-27 to dzien epoki 20784 (parzysty), 2026-11-28 to 20785.
        assertThat(CandleBuckets.bucketStart(Timeframe.D2, at("2026-11-28T12:00:00Z"))).isEqualTo(at("2026-11-27T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.D2, at("2026-11-29T00:00:00Z"))).isEqualTo(at("2026-11-29T00:00:00Z"));
    }

    @Test
    void shouldTreatTheBucketOpenAsInclusiveAndItsEndAsExclusive() {
        assertThat(CandleBuckets.isBucketStart(Timeframe.H1, at("2026-11-28T13:00:00Z"))).isTrue();
        assertThat(CandleBuckets.isBucketStart(Timeframe.H1, at("2026-11-28T13:00:00.001Z"))).isFalse();
        assertThat(CandleBuckets.bucketStart(Timeframe.H1, at("2026-11-28T13:59:59.999Z"))).isEqualTo(at("2026-11-28T13:00:00Z"));
    }

    @Test
    void shouldAlignBeforeTheEpochToo() {
        // floorDiv, nie dzielenie: przed 1970 zwykle "/" zaokraglaloby w strone zera, czyli w przyszlosc.
        assertThat(CandleBuckets.bucketStart(Timeframe.D1, at("1969-12-31T12:00:00Z"))).isEqualTo(at("1969-12-31T00:00:00Z"));
        assertThat(CandleBuckets.bucketStart(Timeframe.W1, at("1970-01-01T00:00:00Z"))).isEqualTo(at("1969-12-29T00:00:00Z"));
    }
}
