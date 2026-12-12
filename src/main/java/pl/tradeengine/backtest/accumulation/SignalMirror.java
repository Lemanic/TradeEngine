package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;

import java.util.List;

/**
 * Turns selling into buying, so profit-taking runs through the accumulation simulator and scorer unchanged.
 *
 * <p>Prices become {@code 1/p} — the price of a dollar in BTC — and the oscillator is negated, with the
 * crosses swapped. A peak of wt1 above +60 is then a trough below −60; a sale at the peak is a "purchase of
 * dollars" at the cheapest moment; "the next buy at least 1% lower" is "the next sale at least ~1% higher";
 * and the scorer's edge over DCA reads directly as how much more USD the sales got than selling evenly.
 * {@code 1/p} rather than {@code −p} because the scorer divides by prices.
 */
public final class SignalMirror {

    private SignalMirror() {
    }

    public static Bar bar(Bar b) {
        return new Bar(b.openTime(), b.closeTime(), 1 / b.low(), 1 / b.high(), 1 / b.close(),
                -b.wt1(), -b.wt2(), b.crossDown(), b.crossUp());
    }

    public static List<Bar> bars(List<Bar> bars) {
        return bars.stream().map(SignalMirror::bar).toList();
    }

    public static Candle candle(Candle c) {
        return new Candle(c.open(), c.close(), 1 / c.low(), 1 / c.high(), 1 / c.closePrice());
    }

    public static List<Candle> candles(List<Candle> candles) {
        return candles.stream().map(SignalMirror::candle).toList();
    }

    public static double[] prices(double[] prices) {
        double[] out = new double[prices.length];
        for (int i = 0; i < prices.length; i++) {
            out[i] = 1 / prices[i];
        }
        return out;
    }

    /**
     * A run simulated on mirrored data, back in real terms: every "buy" is a sale at its real price (its
     * {@code low} is the high of the selling candle), wt1 values carry their real sign, and a cycle's
     * {@code lowestContextWt1} is the highest real one.
     */
    public static Result result(Result mirrored) {
        return new Result(mirrored.cycles().stream().map(SignalMirror::cycle).toList());
    }

    private static Cycle cycle(Cycle c) {
        return new Cycle(c.number(), c.start(), c.contextTrough(), c.end(), -c.startContextWt1(), -c.lowestContextWt1(),
                1 / c.low(), 1 / c.high(), c.buys().stream().map(SignalMirror::sale).toList());
    }

    private static Buy sale(Buy b) {
        return new Buy(b.cycle(), b.number(), b.barOpen(), b.time(), 1 / b.price(), 1 / b.low(),
                -b.contextWt1(), -b.windowWt1(), -b.entryWt1());
    }
}
