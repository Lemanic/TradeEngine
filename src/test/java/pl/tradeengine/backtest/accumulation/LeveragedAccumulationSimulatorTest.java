package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.LeveragedAccumulationSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.LeveragedAccumulationSimulator.Settings;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Path;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class LeveragedAccumulationSimulatorTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);
    private static final long T0 = JAN.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    private static final long STEP = 5 * 60_000L;

    @Test
    void onSpotABuyIsShrunkToTheCashLeft() {
        LeveragedAccumulationSimulator sim = sim(0.6, 1.0, 0, 0, flat(3, 100));

        Outcome o = sim.run(List.of(signal(1, 100), signal(2, 100)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.btc()).isCloseTo(10, within(1e-9));    // 600 + 400, never past 1x
        assertThat(o.loan()).isCloseTo(0, within(1e-9));
        assertThat(o.maxExposureUsed()).isCloseTo(1, within(1e-9));
    }

    @Test
    void withATwoTimesCapItBorrowsUpToTwiceTheEquityAndNoMore() {
        LeveragedAccumulationSimulator sim = sim(1.0, 2.0, 0, 0, flat(4, 100));

        Outcome o = sim.run(List.of(signal(1, 100), signal(2, 100), signal(3, 100)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.btc()).isCloseTo(20, within(1e-9));
        assertThat(o.loan()).isCloseTo(1000, within(1e-9));
        assertThat(o.buys()).isEqualTo(2);                 // the third finds no room
        assertThat(o.equity()).isCloseTo(1000, within(1e-9));
    }

    @Test
    void theLoanCostsItsYearlyRateOverTheTimeItIsOpen() {
        // 2x at 100, then a candle closing one year later at the same price: 10% of the 1000 borrowed.
        long year = (long) (365.25 * 24 * 3600 * 1000);
        Path path = new Path(new long[]{T0, T0 + STEP, T0 + STEP + year - STEP}, new long[]{T0 + STEP, T0 + 2 * STEP, T0 + STEP + year},
                new double[]{100, 100, 100}, new double[]{100, 100, 100}, new double[]{100, 100, 100});
        LeveragedAccumulationSimulator sim = sim(1.0, 2.0, 0, 0.10, path);

        Outcome o = sim.run(List.of(signal(1, 100), signal(1, 100)), List.of(), JAN, JAN.plusMonths(13));

        assertThat(o.fundingPaid()).isCloseTo(100, within(1e-3));
        assertThat(o.equity()).isCloseTo(900, within(1e-3));
    }

    @Test
    void aDeepEnoughDropLiquidatesThePotAndItStopsTrading() {
        // 20 BTC on 1000 of equity. At a low of 52: equity 40 against a 1040 position, under 5% maintenance.
        Path path = path(new double[][]{{100, 100, 100}, {100, 100, 100}, {60, 52, 55}, {55, 55, 80}});
        LeveragedAccumulationSimulator sim = new LeveragedAccumulationSimulator(new Settings(1000, 1.0, 2.0, 0, 0, 0.05), path);

        Outcome o = sim.run(List.of(signal(1, 100), signal(2, 100), signal(4, 80)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.liquidated()).isTrue();
        assertThat(o.equity()).isCloseTo(40, within(1e-9));
        assertThat(o.buys()).isEqualTo(2);
    }

    @Test
    void aSellSignalSellsEverythingAboveTheCore() {
        LeveragedAccumulationSimulator sim = sim(1.0, 1.0, 0.5, 0, flat(3, 100));

        Outcome o = sim.run(List.of(signal(1, 100)), List.of(signal(2, 120)), JAN, JAN.plusMonths(1));

        assertThat(o.btc()).isCloseTo(5, within(1e-9));
        assertThat(o.sells()).isEqualTo(1);
        assertThat(o.equity()).isCloseTo(5 * 120 + 5 * 100, within(1e-9));
    }

    @Test
    void buyAndHoldIsMarkedAlongside() {
        Path path = path(new double[][]{{100, 100, 100}, {150, 150, 150}, {75, 75, 75}});
        LeveragedAccumulationSimulator sim = sim(0.1, 1.0, 0, 0, path);

        Outcome o = sim.run(List.of(), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.holdReturnPct()).isCloseTo(-25, within(1e-9));
        assertThat(o.holdMaxDrawdownPct()).isCloseTo(-50, within(1e-9));
        assertThat(o.returnPct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void withoutMaintenanceNothingIsLiquidatedButTheClosestCallIsRecorded() {
        Path path = path(new double[][]{{100, 100, 100}, {100, 100, 100}, {60, 52, 55}, {55, 55, 80}});
        LeveragedAccumulationSimulator sim = new LeveragedAccumulationSimulator(new Settings(1000, 1.0, 2.0, 0, 0, 0), path);

        Outcome o = sim.run(List.of(signal(1, 100), signal(2, 100)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.liquidated()).isFalse();
        assertThat(o.minMarginRatio()).isCloseTo(40.0 / 1040, within(1e-9));
        assertThat(o.equity()).isCloseTo(20 * 80 - 1000, within(1e-9));
    }

    @Test
    void aLadderSizesBuysByTheirNumberInTheCycle() {
        LeveragedAccumulationSimulator sim = new LeveragedAccumulationSimulator(
                new Settings(1000, 0.1, 2.0, 0, 0, 0, new double[]{0.05, 0.10, 0.20}), flat(5, 100));
        List<CompoundingSimulator.NumberedSignal> buys = List.of(
                new CompoundingSimulator.NumberedSignal(signal(1, 100), 1),
                new CompoundingSimulator.NumberedSignal(signal(2, 100), 2),
                new CompoundingSimulator.NumberedSignal(signal(3, 100), 3),
                new CompoundingSimulator.NumberedSignal(signal(4, 100), 4));

        Outcome o = sim.runNumbered(buys, List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.btc()).isCloseTo((50 + 100 + 200) / 100.0, within(1e-9));   // equity stays 1000 at a flat price
        assertThat(o.buys()).isEqualTo(3);
    }

    private static LeveragedAccumulationSimulator sim(double buyFraction, double maxExposure, double core, double apr, Path path) {
        return new LeveragedAccumulationSimulator(new Settings(1000, buyFraction, maxExposure, core, apr, 0.0125), path);
    }

    private static Path flat(int n, double price) {
        double[][] c = new double[n][];
        for (int i = 0; i < n; i++) {
            c[i] = new double[]{price, price, price};
        }
        return path(c);
    }

    /** M5 candles from T0, each {open, low, close}. */
    private static Path path(double[][] candles) {
        int n = candles.length;
        long[] openMs = new long[n];
        long[] closeMs = new long[n];
        double[] open = new double[n];
        double[] low = new double[n];
        double[] close = new double[n];
        for (int i = 0; i < n; i++) {
            openMs[i] = T0 + i * STEP;
            closeMs[i] = T0 + (i + 1) * STEP;
            open[i] = candles[i][0];
            low[i] = candles[i][1];
            close[i] = candles[i][2];
        }
        return new Path(openMs, closeMs, open, low, close);
    }

    private static Signal signal(int candle, double price) {
        return new Signal(Instant.ofEpochMilli(T0 + candle * STEP), price);
    }
}
