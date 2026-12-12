package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToDoubleBiFunction;

/**
 * The buy signals as trades: every buy opens a long with a stop loss, a sell signal takes profit on everything
 * open. One compounding pot, spot only — a position never costs more than the cash in hand. Pure, no Spring.
 *
 * <p>Sizing: {@link Sizing#RISK} buys so that the stop costs {@code sizingValue} of equity (1% → stop 5% below
 * means 20% of equity); {@link Sizing#FIXED} buys {@code sizingValue} of equity whatever the stop. Equity is
 * cash plus open positions at the last close.
 *
 * <p>Walked candle by candle on the entry timeframe (M5). On each candle, in this order: open positions whose
 * stop the candle's low reaches are closed at the stop (at the open when the candle gaps below it); a sell signal
 * closing on that candle closes everything at its price; a buy signal closing on it opens a position at its
 * price. A buy-and-hold pot (everything bought at the first close) is marked on the same candles for comparison.
 */
public final class StopTradeSimulator {

    public enum Sizing { RISK, FIXED }

    public record Settings(double initialCapital, Sizing sizing, double sizingValue) {
        public Settings {
            if (initialCapital <= 0 || sizingValue <= 0 || sizingValue > 1) {
                throw new IllegalArgumentException("need positive capital and a sizing value in (0, 1]");
            }
        }
    }

    /** Candles the trades are walked on, sorted, with open/close times in epoch ms. */
    public record Path(long[] openMs, long[] closeMs, double[] open, double[] low, double[] close) {}

    /** Where the stop goes: its distance below the entry price, from the entry time and price. */
    public record StopRule(String label, ToDoubleBiFunction<Instant, Double> distance) {}

    public record Trade(Instant entry, double entryPrice, double stop, double qty, Instant exit, double exitPrice,
                        boolean stopped, boolean open) {
        public double pnl() {
            return (exitPrice - entryPrice) * qty;
        }

        /** Profit in units of the risk taken (entry − stop). */
        public double r() {
            return (exitPrice - entryPrice) / (entryPrice - stop);
        }
    }

    public record Outcome(double initialCapital, double equity, double maxDrawdownPct, double holdEquity,
                          double holdMaxDrawdownPct, List<Trade> trades, int cappedByCash, double maxExposurePct,
                          double avgExposurePct) {

        public double returnPct() {
            return (equity / initialCapital - 1) * 100;
        }

        public double holdReturnPct() {
            return (holdEquity / initialCapital - 1) * 100;
        }

        public List<Trade> closed() {
            return trades.stream().filter(t -> !t.open()).toList();
        }

        public double winRatePct() {
            List<Trade> c = closed();
            return c.isEmpty() ? Double.NaN : 100.0 * c.stream().filter(t -> t.pnl() > 0).count() / c.size();
        }

        public double stoppedPct() {
            List<Trade> c = closed();
            return c.isEmpty() ? Double.NaN : 100.0 * c.stream().filter(Trade::stopped).count() / c.size();
        }

        public double avgR() {
            return closed().stream().mapToDouble(Trade::r).average().orElse(Double.NaN);
        }

        public double profitFactor() {
            double won = closed().stream().mapToDouble(Trade::pnl).filter(p -> p > 0).sum();
            double lost = -closed().stream().mapToDouble(Trade::pnl).filter(p -> p < 0).sum();
            return lost == 0 ? Double.POSITIVE_INFINITY : won / lost;
        }
    }

    private final Settings settings;
    private final Path path;

    public StopTradeSimulator(Settings settings, Path path) {
        this.settings = settings;
        this.path = path;
    }

    public Outcome run(List<Signal> allBuys, List<Signal> allSells, StopRule stopRule, YearMonth from, YearMonth toExclusive) {
        long a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        List<Signal> buys = sorted(allBuys, a, b);
        List<Signal> sells = sorted(allSells, a, b);
        int first = lowerBound(path.closeMs(), a + 1);
        int end = lowerBound(path.closeMs(), b + 1);   // candles closing in (a, b]

        double cash = settings.initialCapital();
        List<double[]> open = new ArrayList<>();          // {entryMs, entryPrice, stop, qty}
        List<Trade> trades = new ArrayList<>();
        double peak = cash;
        double maxDd = 0;
        double holdBtc = Double.NaN;
        double holdPeak = 0;
        double holdMaxDd = 0;
        double maxExposure = 0;
        double exposureSum = 0;
        int marks = 0;
        int capped = 0;
        int bi = 0;
        int si = 0;
        for (int i = first; i < end; i++) {
            long closeMs = path.closeMs()[i];
            // 1. stops, intrabar
            for (var it = open.iterator(); it.hasNext(); ) {
                double[] p = it.next();
                if (path.low()[i] <= p[2]) {
                    double fill = Math.min(p[2], path.open()[i]);
                    cash += p[3] * fill;
                    trades.add(trade(p, path.closeMs()[i], fill, true, false));
                    it.remove();
                }
            }
            // 2. take profit on a sell signal closing on this candle
            boolean sellNow = false;
            double sellPrice = 0;
            while (si < sells.size() && sells.get(si).time().toEpochMilli() <= closeMs) {
                sellNow = true;
                sellPrice = sells.get(si).price();
                si++;
            }
            if (sellNow) {
                for (double[] p : open) {
                    cash += p[3] * sellPrice;
                    trades.add(trade(p, closeMs, sellPrice, false, false));
                }
                open.clear();
            }
            // 3. entries
            while (bi < buys.size() && buys.get(bi).time().toEpochMilli() <= closeMs) {
                Signal s = buys.get(bi++);
                double price = s.price();
                double equity = cash + positions(open, path.close()[i]);
                double distance = stopRule.distance().applyAsDouble(s.time(), price);
                if (!(distance > 0) || distance >= price) {
                    continue;
                }
                double cost = settings.sizing() == Sizing.RISK
                        ? settings.sizingValue() * equity / distance * price
                        : settings.sizingValue() * equity;
                if (cost > cash) {
                    cost = cash;
                    capped++;
                }
                if (cost <= 1e-9) {
                    continue;
                }
                cash -= cost;
                open.add(new double[]{s.time().toEpochMilli(), price, price - distance, cost / price});
            }
            // mark
            double price = path.close()[i];
            if (Double.isNaN(holdBtc)) {
                holdBtc = settings.initialCapital() / price;
            }
            double invested = positions(open, price);
            double equity = cash + invested;
            peak = Math.max(peak, equity);
            maxDd = Math.min(maxDd, equity / peak - 1);
            double hold = holdBtc * price;
            holdPeak = Math.max(holdPeak, hold);
            holdMaxDd = Math.min(holdMaxDd, hold / holdPeak - 1);
            maxExposure = Math.max(maxExposure, invested / equity);
            exposureSum += invested / equity;
            marks++;
        }
        double last = end > first ? path.close()[end - 1] : Double.NaN;
        for (double[] p : open) {
            trades.add(trade(p, end > first ? path.closeMs()[end - 1] : b, last, false, true));
        }
        double equity = cash + positions(open, last);
        return new Outcome(settings.initialCapital(), equity, maxDd * 100, holdBtc * last, holdMaxDd * 100,
                List.copyOf(trades), capped, maxExposure * 100, marks == 0 ? 0 : exposureSum / marks * 100);
    }

    private static Trade trade(double[] p, long exitMs, double exitPrice, boolean stopped, boolean stillOpen) {
        return new Trade(Instant.ofEpochMilli((long) p[0]), p[1], p[2], p[3], Instant.ofEpochMilli(exitMs), exitPrice,
                stopped, stillOpen);
    }

    private static double positions(List<double[]> open, double price) {
        double v = 0;
        for (double[] p : open) {
            v += p[3] * price;
        }
        return v;
    }

    private static List<Signal> sorted(List<Signal> signals, long a, long b) {
        return signals.stream().filter(s -> s.time().toEpochMilli() >= a && s.time().toEpochMilli() < b)
                .sorted(Comparator.comparing(Signal::time)).toList();
    }

    private static int lowerBound(long[] values, long key) {
        int i = Arrays.binarySearch(values, key);
        if (i < 0) {
            return -i - 1;
        }
        while (i > 0 && values[i - 1] == key) {
            i--;
        }
        return i;
    }

    /** Wilder's ATR({@code period}) of {@code candles}, by close time, for stops measured in ATR. */
    public static StopRule atrStop(String label, long[] closeMs, double[] high, double[] low, double[] close,
                                   int period, double multiple) {
        double[] atr = new double[close.length];
        double value = Double.NaN;
        for (int i = 0; i < close.length; i++) {
            double tr = i == 0 ? high[i] - low[i]
                    : Math.max(high[i] - low[i], Math.max(Math.abs(high[i] - close[i - 1]), Math.abs(low[i] - close[i - 1])));
            value = i < period ? (i == 0 ? tr : (value * i + tr) / (i + 1)) : (value * (period - 1) + tr) / period;
            atr[i] = value;
        }
        return new StopRule(label, (time, price) -> {
            // the last candle closed at or before the entry
            int i = lowerBound(closeMs, time.toEpochMilli() + 1) - 1;
            return i < period ? Double.NaN : multiple * atr[i];
        });
    }

    public static StopRule percentStop(String label, double pct) {
        return new StopRule(label, (time, price) -> price * pct / 100);
    }

    /** Convenience for tests and callers: how long a trade was held. */
    public static Duration held(Trade t) {
        return Duration.between(t.entry(), t.exit());
    }
}
