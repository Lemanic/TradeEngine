package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;

import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MomentumAccumulationSimulatorTest {

    private static final ZonedDateTime T0 = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final Config CONFIG = new Config(-50, -60, 1.0, 3);

    // The usual setup: an H4 cycle and an H1 window both open on the candles closing at 04:00.
    private final List<Bar> h4 = new ArrayList<>(List.of(h4(1, falling(-55))));
    private final List<Bar> h1 = new ArrayList<>(List.of(h1(4, crossDown(-65))));
    private final List<Bar> m5 = new ArrayList<>();

    @Test
    void buysTheFirstM5TroughOnceCycleAndWindowAreOpen() {
        m5.add(m5(245, 100, false));
        m5.add(m5(250, 99, true));

        Result r = run();

        assertThat(r.buys()).singleElement().satisfies(b -> {
            assertThat(b.time()).isEqualTo(T0.plusMinutes(250));
            assertThat(b.price()).isEqualTo(99);
            assertThat(b.cycle()).isEqualTo(1);
            assertThat(b.number()).isEqualTo(1);
            assertThat(b.contextWt1()).isEqualTo(-55);
            assertThat(b.windowWt1()).isEqualTo(-65);
        });
    }

    @Test
    void noCycleWhileH4StaysAtOrAboveTheLevel() {
        h4.set(0, h4(1, falling(-50)));
        m5.add(m5(250, 99, true));

        Result r = run();

        assertThat(r.cycles()).isEmpty();
        assertThat(r.buys()).isEmpty();
    }

    @Test
    void noCycleWhenH4IsBelowTheLevelButAlreadyRising() {
        h4.set(0, h4(1, rising(-70)));
        m5.add(m5(250, 99, true));

        assertThat(run().cycles()).isEmpty();
    }

    @Test
    void noBuyWhileH1StaysAtOrAboveItsLevel() {
        h1.set(0, h1(4, crossDown(-60)));
        m5.add(m5(250, 99, true));

        Result r = run();

        assertThat(r.cycles()).hasSize(1);
        assertThat(r.buys()).isEmpty();
    }

    @Test
    void anM5CandleSeesOnlyHigherCandlesClosedByItsOpen() {
        // The M5 trough closes at 04:00 together with the H4 and H1 candles that open cycle and window.
        m5.add(m5(240, 99, true));

        assertThat(run().buys()).isEmpty();
    }

    @Test
    void aWindowOpenedBeforeTheCycleStillCounts() {
        h1.set(0, h1(2, crossDown(-65)));
        m5.add(m5(250, 99, true));

        assertThat(run().buys()).hasSize(1);
    }

    @Test
    void buysOnlyOncePerH1WindowEvenWhenPriceKeepsFalling() {
        m5.add(m5(250, 100, true));
        m5.add(m5(280, 90, true));

        assertThat(run().buys()).extracting(Buy::price).containsExactly(100.0);
    }

    @Test
    void theWindowClosesAtTheH1TroughAndDoesNotReopenInTheRisingWave() {
        h1.add(h1(5, crossUp(-70)));
        h1.add(h1(6, rising(-65)));   // still below -60, but the wave already turned
        m5.add(m5(370, 90, true));

        assertThat(run().buys()).isEmpty();
    }

    @Test
    void aNewH1WindowBuysAgainOnlyOncePriceIsAtLeastOnePercentLower() {
        m5.add(m5(250, 100, true));
        h1.add(h1(5, crossUp(-70)));
        h1.add(h1(6, crossDown(-62)));
        m5.add(m5(370, 99.5, true));     // 0.5% lower: skipped, the window keeps waiting
        m5.add(m5(380, 99.01, true));    // 0.99% lower: still skipped
        m5.add(m5(390, 99.0, true));     // exactly 1% lower: bought

        Result r = run();

        assertThat(r.buys()).extracting(Buy::price).containsExactly(100.0, 99.0);
        assertThat(r.buys()).extracting(Buy::number).containsExactly(1, 2);
    }

    @Test
    void theCycleEndsOnTheThirdH4CloseAfterItsTroughAndBuysUntilThen() {
        h4.add(h4(2, crossUp(-60)));     // trough, closes 08:00
        h4.add(h4(3, rising(-45)));
        h4.add(h4(4, rising(-35)));
        h4.add(h4(5, rising(-25)));      // third close after the trough, 20:00: the cycle ends here
        m5.add(m5(18 * 60 + 55, 100, true));   // closes 18:55 — after the H4 trough, still in
        h1.add(h1(19, crossUp(-70)));
        h1.add(h1(20, crossDown(-61)));
        m5.add(m5(20 * 60 + 5, 50, true));     // 20:05 — new window, far lower, but the cycle is over

        Result r = run();

        assertThat(r.cycles()).singleElement().satisfies(c -> {
            assertThat(c.start()).isEqualTo(T0.plusHours(4));
            assertThat(c.contextTrough()).isEqualTo(T0.plusHours(8));
            assertThat(c.end()).isEqualTo(T0.plusHours(20));
            assertThat(c.lowestContextWt1()).isEqualTo(-60);
        });
        assertThat(r.buys()).extracting(Buy::price).containsExactly(100.0);
    }

    @Test
    void aNewCycleStartsFromScratchWithoutTheOnePercentRule() {
        h4.add(h4(2, crossUp(-60)));
        h4.add(h4(3, rising(-45)));
        h4.add(h4(4, rising(-40)));
        h4.add(h4(5, rising(-35)));      // first cycle ends at 20:00
        h4.add(h4(6, crossDown(-52)));   // second starts at 24:00
        m5.add(m5(250, 100, true));
        h1.add(h1(5, crossUp(-70)));
        h1.add(h1(24, crossDown(-61)));
        m5.add(m5(24 * 60 + 5, 105, true));    // higher than the last buy, but a new cycle

        Result r = run();

        assertThat(r.cycles()).extracting(Cycle::number).containsExactly(1, 2);
        assertThat(r.cycles().get(1).finished()).isFalse();
        assertThat(r.buys()).extracting(Buy::cycle, Buy::price)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1, 100.0),
                        org.assertj.core.groups.Tuple.tuple(2, 105.0));
    }

    @Test
    void theClosingH4CandleStartsTheNextCycleWhenItIsBelowTheLevelAndFalling() {
        h4.add(h4(2, crossUp(-60)));
        h4.add(h4(3, crossDown(-58)));
        h4.add(h4(4, falling(-62)));
        h4.add(h4(5, falling(-66)));     // ends cycle 1 and starts cycle 2 on the same close

        Result r = run();

        assertThat(r.cycles()).extracting(Cycle::start, Cycle::end).containsExactly(
                org.assertj.core.groups.Tuple.tuple(T0.plusHours(4), T0.plusHours(20)),
                org.assertj.core.groups.Tuple.tuple(T0.plusHours(20), null));
    }

    @Test
    void anUnfinishedCycleIsReportedWithItsM5Range() {
        m5.add(m5(250, 100, false, 103, 97));
        m5.add(m5(255, 99, false, 101, 95));

        assertThat(run().cycles()).singleElement().satisfies(c -> {
            assertThat(c.finished()).isFalse();
            assertThat(c.high()).isEqualTo(103);
            assertThat(c.low()).isEqualTo(95);
        });
    }

    private Result run() {
        return new MomentumAccumulationSimulator(CONFIG).run(m5, h1, h4);
    }

    private record Wt(double wt1, double wt2, boolean up, boolean down) {}

    private static Wt falling(double wt1) {
        return new Wt(wt1, wt1 + 5, false, false);
    }

    private static Wt rising(double wt1) {
        return new Wt(wt1, wt1 - 5, false, false);
    }

    private static Wt crossUp(double wt1) {
        return new Wt(wt1, wt1 - 1, true, false);
    }

    private static Wt crossDown(double wt1) {
        return new Wt(wt1, wt1 + 1, false, true);
    }

    /** The {@code n}-th H4 candle, closing {@code 4n} hours after {@code T0}. */
    private static Bar h4(int n, Wt wt) {
        return bar(T0.plusHours(4L * n), Duration.ofHours(4), 100, 100, 100, wt);
    }

    /** The H1 candle closing {@code hour} hours after {@code T0}. */
    private static Bar h1(int hour, Wt wt) {
        return bar(T0.plusHours(hour), Duration.ofHours(1), 100, 100, 100, wt);
    }

    private static Bar m5(int closeMinute, double close, boolean trough) {
        return m5(closeMinute, close, trough, close, close);
    }

    private static Bar m5(int closeMinute, double close, boolean trough, double high, double low) {
        return bar(T0.plusMinutes(closeMinute), Duration.ofMinutes(5), high, low, close,
                trough ? crossUp(-30) : falling(-30));
    }

    private static Bar bar(ZonedDateTime close, Duration length, double high, double low, double price, Wt wt) {
        return new Bar(close.minus(length), close, high, low, price, wt.wt1(), wt.wt2(), wt.up(), wt.down());
    }
}
