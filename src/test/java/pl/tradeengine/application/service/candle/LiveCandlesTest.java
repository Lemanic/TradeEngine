package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class LiveCandlesTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant OPEN = Instant.parse("2026-12-30T11:00:00Z");

    @Test
    void keepsTheLatestUpdateObservedWhenItArrived() {
        LiveCandles live = new LiveCandles(Clock.fixed(OPEN.plusSeconds(90), ZoneOffset.UTC));

        live.onLiveUpdate(m5(OPEN, "44500"));

        assertThat(live.latest(BTC)).hasValueSatisfying(l -> {
            assertThat(l.candle().close()).isEqualByComparingTo("44500");
            assertThat(l.observedAt()).isEqualTo(OPEN.plusSeconds(90));
        });
        assertThat(live.latest(new Symbol("TAOBUSD"))).isEmpty();
    }

    @Test
    void aCandleResentAfterItsCloseCountsAsObservedAtItsClose() {
        LiveCandles live = new LiveCandles(Clock.fixed(OPEN.plusSeconds(3600), ZoneOffset.UTC));

        live.onLiveUpdate(m5(OPEN, "44500"));

        assertThat(live.latest(BTC).orElseThrow().observedAt()).isEqualTo(OPEN.plusSeconds(300));
    }

    @Test
    void anOlderCandleArrivingLateDoesNotReplaceANewerOne() {
        LiveCandles live = new LiveCandles(Clock.fixed(OPEN.plusSeconds(400), ZoneOffset.UTC));

        live.onLiveUpdate(m5(OPEN.plusSeconds(300), "44600"));
        live.onLiveUpdate(m5(OPEN, "44500"));

        assertThat(live.latest(BTC).orElseThrow().candle().close()).isEqualByComparingTo("44600");
    }

    private static Candle m5(Instant open, String close) {
        BigDecimal price = new BigDecimal(close);
        return new Candle(BTC, Timeframe.M5, open, price, price, price, price, BigDecimal.ONE);
    }
}
