package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SignalMirrorTest {

    private static final ZonedDateTime T0 = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    @Test
    void aMirroredBarHasInvertedPricesNegatedOscillatorAndSwappedCrosses() {
        Bar b = new Bar(T0, T0.plusHours(1), 200, 100, 150, 65, 60, true, false);

        Bar m = SignalMirror.bar(b);

        assertThat(m.high()).isEqualTo(1.0 / 100);
        assertThat(m.low()).isEqualTo(1.0 / 200);
        assertThat(m.close()).isEqualTo(1.0 / 150);
        assertThat(m.wt1()).isEqualTo(-65);
        assertThat(m.wt2()).isEqualTo(-60);
        assertThat(m.crossUp()).isFalse();
        assertThat(m.crossDown()).isTrue();
        Bar back = SignalMirror.bar(m);
        assertThat(back.high()).isCloseTo(200, within(1e-9));
        assertThat(back.low()).isCloseTo(100, within(1e-9));
        assertThat(back.crossUp()).isTrue();
    }

    @Test
    void aMirroredCandleSwapsHighAndLow() {
        Instant open = T0.toInstant();
        Candle m = SignalMirror.candle(new Candle(open, open.plus(Duration.ofDays(1)), 200, 100, 150));

        assertThat(m.high()).isEqualTo(1.0 / 100);
        assertThat(m.low()).isEqualTo(1.0 / 200);
        assertThat(m.closePrice()).isEqualTo(1.0 / 150);
    }

    @Test
    void theAccumulationRuleOnMirroredBarsSellsAtTheEntryPeakAndReportsRealValues() {
        // Real world: H4 above +55 and rising (cycle), H1 wave rising above +65 (window), an M5 peak (cross down).
        List<Bar> h4 = List.of(bar(T0.plusHours(4), Duration.ofHours(4), 100, 55, 50, false, false));
        List<Bar> h1 = List.of(bar(T0.plusHours(4), Duration.ofHours(1), 100, 65, 64, true, false));
        List<Bar> m5 = List.of(bar(T0.plusMinutes(250), Duration.ofMinutes(5), 120, 30, 31, false, true));

        Result mirrored = new MomentumAccumulationSimulator(new Config(-50, -60, 1, 3))
                .run(SignalMirror.bars(m5), SignalMirror.bars(h1), SignalMirror.bars(h4));
        Result real = SignalMirror.result(mirrored);

        assertThat(real.buys()).singleElement().satisfies(sale -> {
            assertThat(sale.time()).isEqualTo(T0.plusMinutes(250));
            assertThat(sale.price()).isCloseTo(120, within(1e-9));
            assertThat(sale.contextWt1()).isEqualTo(55);
            assertThat(sale.windowWt1()).isEqualTo(65);
            assertThat(sale.entryWt1()).isEqualTo(30);
        });
        assertThat(real.cycles().getFirst().lowestContextWt1()).isEqualTo(55);
    }

    @Test
    void theNextSaleInACycleMustBeAtLeastAboutOnePercentHigher() {
        List<Bar> h4 = List.of(bar(T0.plusHours(4), Duration.ofHours(4), 100, 55, 50, false, false));
        List<Bar> h1 = List.of(
                bar(T0.plusHours(4), Duration.ofHours(1), 100, 65, 64, true, false),
                bar(T0.plusHours(5), Duration.ofHours(1), 100, 70, 71, false, true),    // window ends at the H1 peak
                bar(T0.plusHours(6), Duration.ofHours(1), 100, 66, 65, true, false));   // a new rising wave
        List<Bar> m5 = List.of(
                bar(T0.plusMinutes(250), Duration.ofMinutes(5), 100, 30, 31, false, true),
                bar(T0.plusMinutes(370), Duration.ofMinutes(5), 100.5, 30, 31, false, true),  // only 0.5% higher: skipped
                bar(T0.plusMinutes(380), Duration.ofMinutes(5), 102, 30, 31, false, true));   // 2% higher: sold

        Result real = SignalMirror.result(new MomentumAccumulationSimulator(new Config(-50, -60, 1, 3))
                .run(SignalMirror.bars(m5), SignalMirror.bars(h1), SignalMirror.bars(h4)));

        assertThat(real.buys()).extracting(Buy::price).containsExactly(100.0, 102.0);
    }

    /** A flat candle at {@code price}, closing at {@code close}. */
    private static Bar bar(ZonedDateTime close, Duration length, double price, double wt1, double wt2,
                           boolean crossUp, boolean crossDown) {
        return new Bar(close.minus(length), close, price, price, price, wt1, wt2, crossUp, crossDown);
    }
}
