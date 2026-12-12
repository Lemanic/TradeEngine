package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CandleResamplerTest {

    private static final ZonedDateTime T0 = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final Symbol BTC = new Symbol("BTC");

    @Test
    void buildsOhlcFromTheFirstOpenTheExtremesAndTheLastClose() {
        List<PriceCandle> m5 = List.of(
                m5(0, "10", "12", "9", "11"),
                m5(5, "11", "15", "10", "14"),
                m5(10, "14", "14", "7", "8"));

        List<PriceCandle> m15 = CandleResampler.resample(m5, Timeframe.M15);

        assertThat(m15).singleElement().satisfies(c -> {
            assertThat(c.timeframe()).isEqualTo(Timeframe.M15);
            assertThat(c.openTime()).isEqualTo(T0);
            assertThat(c.closeTime()).isEqualTo(T0.plusMinutes(15));
            assertThat(c.open()).isEqualByComparingTo("10");
            assertThat(c.high()).isEqualByComparingTo("15");
            assertThat(c.low()).isEqualByComparingTo("7");
            assertThat(c.close()).isEqualByComparingTo("8");
        });
    }

    @Test
    void alignsH4ToUtcMidnightNotToTheFirstCandle() {
        List<PriceCandle> m5 = new ArrayList<>();
        for (int minute = 3 * 60; minute < 8 * 60; minute += 5) {   // 03:00 … 07:55
            m5.add(m5(minute, "1", "1", "1", "1"));
        }

        List<PriceCandle> h4 = CandleResampler.resample(m5, Timeframe.H4);

        assertThat(h4).extracting(PriceCandle::openTime).containsExactly(T0, T0.plusHours(4));
    }

    @Test
    void keepsABucketWithAHoleButDropsTheLastOneWhileItIsStillForming() {
        List<PriceCandle> m5 = List.of(
                m5(0, "1", "1", "1", "1"),
                m5(10, "2", "2", "2", "2"),     // 00:05 missing
                m5(15, "3", "3", "3", "3"));    // the next M15 has only its first candle

        List<PriceCandle> m15 = CandleResampler.resample(m5, Timeframe.M15);

        assertThat(m15).singleElement().satisfies(c -> {
            assertThat(c.openTime()).isEqualTo(T0);
            assertThat(c.close()).isEqualByComparingTo("2");
        });
    }

    private static PriceCandle m5(int minute, String o, String h, String l, String c) {
        ZonedDateTime open = T0.plusMinutes(minute);
        return new PriceCandle(BTC, Timeframe.M5, open, open.plusMinutes(5),
                new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c));
    }
}
