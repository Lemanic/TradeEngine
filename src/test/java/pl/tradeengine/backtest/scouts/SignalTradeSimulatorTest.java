package pl.tradeengine.backtest.scouts;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Alert;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Candle;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Model;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Reason;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Settings;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.SizePolicy;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SignalTradeSimulatorTest {

    private static final long M5 = 300_000;

    /** Candle i spans [i·M5, (i+1)·M5); rows are {open, high, low, close}. */
    private static List<Candle> candles(double[]... ohlc) {
        List<Candle> out = new ArrayList<>();
        for (int i = 0; i < ohlc.length; i++) {
            out.add(new Candle(i * M5, (i + 1) * M5, ohlc[i][0], ohlc[i][1], ohlc[i][2], ohlc[i][3]));
        }
        return out;
    }

    /** An alert at the close of candle i. */
    private static Alert at(int i, double price, int cycle) {
        return new Alert((i + 1) * M5, price, cycle);
    }

    private static Settings tp(Model model, double tp, double sl) {
        return new Settings(model, tp, sl, 0, 1, 1);
    }

    @Test
    void takesProfitOnALaterCandleAtTheTakeProfitPrice() {
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 103, 99.5, 102}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t).singleElement().satisfies(x -> {
            assertThat(x.reason()).isEqualTo(Reason.TP);
            assertThat(x.exitPrice()).isEqualTo(102);
            assertThat(x.netPct()).isCloseTo(2, within(1e-9));
        });
    }

    @Test
    void assumesTheStopWhenOneCandleReachesBoth() {
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 103, 98, 101}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t).singleElement().satisfies(x -> {
            assertThat(x.reason()).isEqualTo(Reason.SL);
            assertThat(x.exitPrice()).isEqualTo(99);
            assertThat(x.ambiguous()).isTrue();
        });
    }

    @Test
    void fillsAStopGappedThroughAtTheOpen() {
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{97, 97.5, 96, 97}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t).singleElement().satisfies(x -> {
            assertThat(x.exitPrice()).isEqualTo(97);
            assertThat(x.ambiguous()).isFalse();
        });
    }

    @Test
    void neverChecksTheCandleThePositionOpenedOn() {
        // the entry candle's low is below the stop, but it happened before the close the alert came at
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), SizePolicy.FULL).run(
                candles(new double[]{100, 100, 95, 100}, new double[]{100, 101, 99.5, 101}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t).singleElement().extracting(Trade::reason).isEqualTo(Reason.END);
    }

    @Test
    void exitsEveryOpenPositionAtTheNextSellAlert() {
        Settings s = new Settings(Model.EACH_ALERT, Double.NaN, 5, 0, 0.25, 4);
        List<Trade> t = new SignalTradeSimulator(s, SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 100, 98, 98}, new double[]{98, 104, 98, 104}),
                List.of(at(0, 100, 1), at(1, 98, 1)), List.of(at(2, 104, -1)));

        assertThat(t).hasSize(2).allSatisfy(x -> {
            assertThat(x.reason()).isEqualTo(Reason.SIGNAL);
            assertThat(x.exitPrice()).isEqualTo(104);
            assertThat(x.size()).isEqualTo(0.25);
        });
    }

    @Test
    void oneAtATimeSkipsAlertsWhileAPositionIsOpen() {
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 5, 5), SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 100, 99, 99}, new double[]{99, 100, 99, 100}),
                List.of(at(0, 100, 1), at(1, 99, 1)), List.of());

        assertThat(t).singleElement().extracting(Trade::entryPrice).isEqualTo(100.0);
    }

    @Test
    void eachAlertStopsOpeningAtMaxOpen() {
        Settings s = new Settings(Model.EACH_ALERT, 5, 5, 0, 0.5, 2);
        List<Trade> t = new SignalTradeSimulator(s, SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 100, 99, 99}, new double[]{99, 99, 98, 98}),
                List.of(at(0, 100, 1), at(1, 99, 1), at(2, 98, 1)), List.of());

        assertThat(t).extracting(Trade::entryPrice).containsExactly(100.0, 99.0);
    }

    @Test
    void chargesTheFeeOnBothSides() {
        Settings s = new Settings(Model.ONE_AT_A_TIME, 2, 1, 0.045, 1, 1);
        List<Trade> t = new SignalTradeSimulator(s, SizePolicy.FULL).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 103, 99.5, 102}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t.getFirst().netPct()).isCloseTo(2 - 0.045 - 0.045 * 1.02, within(1e-9));
    }

    @Test
    void thePolicySeesOnlyTradesClosedBeforeTheEntryAndSizesIt() {
        List<Integer> seen = new ArrayList<>();
        SizePolicy halfAfterALoss = (time, closed) -> {
            seen.add(closed.size());
            return !closed.isEmpty() && closed.getLast().loss() ? 0.1 : 1;
        };
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), halfAfterALoss).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 100, 98, 98}, new double[]{98, 98, 98, 98}),
                List.of(at(0, 100, 1), at(2, 98, 2)), List.of());

        assertThat(seen).containsExactly(0, 1);
        assertThat(t).extracting(Trade::size).containsExactly(1.0, 0.1);
    }

    @Test
    void aZeroMultiplierStillOpensAVirtualPositionOfSizeZero() {
        List<Trade> t = new SignalTradeSimulator(tp(Model.ONE_AT_A_TIME, 2, 1), (time, closed) -> 0).run(
                candles(new double[]{100, 100, 100, 100}, new double[]{100, 103, 99.5, 102}),
                List.of(at(0, 100, 1)), List.of());

        assertThat(t).singleElement().satisfies(x -> {
            assertThat(x.size()).isZero();
            assertThat(x.reason()).isEqualTo(Reason.TP);
            assertThat(x.equityPct()).isZero();
        });
    }
}
