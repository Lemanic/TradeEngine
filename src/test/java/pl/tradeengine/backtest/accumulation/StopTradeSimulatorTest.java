package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Path;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Settings;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Sizing;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.StopRule;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Trade;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class StopTradeSimulatorTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);
    private static final long T0 = JAN.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    private static final long STEP = 5 * 60_000L;
    private static final StopRule FIVE_PCT = StopTradeSimulator.percentStop("5%", 5);

    @Test
    void riskSizingMakesTheStopCostTheRiskShareOfEquity() {
        // 1% risk, stop 5% below 100: the position is 20% of 1000 = 200 USD = 2 BTC; the stop at 95 loses 10 USD.
        Path path = path(new double[][]{{100, 100, 100}, {100, 94, 96}, {96, 96, 96}});
        StopTradeSimulator sim = new StopTradeSimulator(new Settings(1000, Sizing.RISK, 0.01), path);

        Outcome o = sim.run(List.of(signal(1, 100)), List.of(), FIVE_PCT, JAN, JAN.plusMonths(1));

        Trade t = o.trades().getFirst();
        assertThat(t.qty()).isCloseTo(2, within(1e-9));
        assertThat(t.stopped()).isTrue();
        assertThat(t.exitPrice()).isCloseTo(95, within(1e-9));
        assertThat(t.r()).isCloseTo(-1, within(1e-9));
        assertThat(o.equity()).isCloseTo(990, within(1e-9));
    }

    @Test
    void aCandleGappingBelowTheStopFillsAtItsOpen() {
        Path path = path(new double[][]{{100, 100, 100}, {90, 88, 89}});
        StopTradeSimulator sim = new StopTradeSimulator(new Settings(1000, Sizing.FIXED, 0.10), path);

        Outcome o = sim.run(List.of(signal(1, 100)), List.of(), FIVE_PCT, JAN, JAN.plusMonths(1));

        assertThat(o.trades().getFirst().exitPrice()).isCloseTo(90, within(1e-9));
        assertThat(o.equity()).isCloseTo(1000 - 100 + 90, within(1e-9));
    }

    @Test
    void aSellSignalTakesProfitOnEveryOpenPosition() {
        // Two fixed 10% entries at 100 and 98, a sell at 110 closes both.
        Path path = path(new double[][]{{100, 100, 100}, {98, 98, 98}, {110, 105, 110}, {110, 110, 110}});
        StopTradeSimulator sim = new StopTradeSimulator(new Settings(1000, Sizing.FIXED, 0.10), path);

        Outcome o = sim.run(List.of(signal(1, 100), signal(2, 98)), List.of(signal(3, 110)), FIVE_PCT, JAN, JAN.plusMonths(1));

        assertThat(o.trades()).hasSize(2).allSatisfy(t -> {
            assertThat(t.stopped()).isFalse();
            assertThat(t.exitPrice()).isEqualTo(110);
        });
        double first = 100;                   // 10% of 1000 at 100 = 1 BTC
        double second = (900 + 98) * 0.10;    // 10% of equity at 98: cash 900 + 1 BTC × 98
        assertThat(o.equity()).isCloseTo(1000 + first / 100 * 10 + second / 98 * 12, within(1e-9));
        assertThat(o.winRatePct()).isEqualTo(100);
    }

    @Test
    void aPositionNeverCostsMoreThanTheCashInHand() {
        // 1% risk with a 0.5% stop would be 200% of equity: capped at the cash, counted.
        Path path = path(new double[][]{{100, 100, 100}, {100, 100, 100}});
        StopTradeSimulator sim = new StopTradeSimulator(new Settings(1000, Sizing.RISK, 0.01), path);

        Outcome o = sim.run(List.of(signal(1, 100)), List.of(), StopTradeSimulator.percentStop("0.5%", 0.5), JAN, JAN.plusMonths(1));

        assertThat(o.trades().getFirst().qty()).isCloseTo(10, within(1e-9));
        assertThat(o.cappedByCash()).isEqualTo(1);
        assertThat(o.maxExposurePct()).isCloseTo(100, within(1e-9));
    }

    @Test
    void aPositionStillOpenAtTheEndIsMarkedAtTheLastClose() {
        Path path = path(new double[][]{{100, 100, 100}, {120, 118, 120}});
        StopTradeSimulator sim = new StopTradeSimulator(new Settings(1000, Sizing.FIXED, 0.5), path);

        Outcome o = sim.run(List.of(signal(1, 100)), List.of(), FIVE_PCT, JAN, JAN.plusMonths(1));

        assertThat(o.trades().getFirst().open()).isTrue();
        assertThat(o.closed()).isEmpty();
        assertThat(o.equity()).isCloseTo(500 + 5 * 120, within(1e-9));
        assertThat(o.holdEquity()).isCloseTo(1200, within(1e-9));
    }

    @Test
    void anAtrStopUsesTheLastCandleClosedBeforeTheEntry() {
        // Three candles with a true range of 10 each: ATR(2) = 10, a 1.5× stop sits 15 below the entry.
        long[] closeMs = {T0 + 3_600_000, T0 + 7_200_000, T0 + 10_800_000};
        StopRule rule = StopTradeSimulator.atrStop("1.5×ATR", closeMs, new double[]{110, 110, 110},
                new double[]{100, 100, 100}, new double[]{105, 105, 105}, 2, 1.5);

        assertThat(rule.distance().applyAsDouble(Instant.ofEpochMilli(T0 + 10_800_000), 100.0)).isCloseTo(15, within(1e-9));
        assertThat(rule.distance().applyAsDouble(Instant.ofEpochMilli(T0 + 3_600_000), 100.0)).isNaN();   // not warmed up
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

    /** A signal on the close of the {@code candle}-th candle (1-based). */
    private static Signal signal(int candle, double price) {
        return new Signal(Instant.ofEpochMilli(T0 + candle * STEP), price);
    }
}
