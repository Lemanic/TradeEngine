package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Path;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Accumulation without stops, sized in percent of equity, with borrowing up to a hard exposure cap. Pure, no Spring.
 *
 * <ul>
 *     <li>a <b>buy signal</b> buys {@code buyFraction} of equity — or, with a {@code ladder}, the share for its
 *     number within the cycle, buys past the end of the ladder skipped — shrunk so that the position never exceeds
 *     {@code maxExposure} × equity (1 = spot, 2 = at most twice the equity in BTC); above 1 the cash goes
 *     negative — a loan;</li>
 *     <li>a <b>sell signal</b> sells everything above the <b>core</b> ({@code coreFraction} of all BTC bought, never
 *     sold); the dollars repay the loan first;</li>
 *     <li>the loan costs {@code borrowApr} a year, accrued candle by candle;</li>
 *     <li><b>liquidation</b> (only with {@code maintenance} &gt; 0): when, at a candle's low, equity falls to
 *     {@code maintenance} of the position's value, everything is sold at that low and the pot stops trading.
 *     Either way {@code minMarginRatio} records how close it came: the lowest equity / position at any low.</li>
 * </ul>
 * Walked on the entry candles (M5); on each candle stops are not involved — first the liquidation check, then a
 * sell signal, then a buy. Equity is marked at every close for the maximum drawdown.
 */
public final class LeveragedAccumulationSimulator {

    private static final double MS_PER_YEAR = 365.25 * 24 * 3600 * 1000;

    public record Settings(double initialCapital, double buyFraction, double maxExposure, double coreFraction,
                           double borrowApr, double maintenance, double[] ladder) {
        public Settings {
            if (initialCapital <= 0 || buyFraction <= 0 || buyFraction > 1 || maxExposure < 1 || coreFraction < 0
                    || coreFraction > 1 || borrowApr < 0 || maintenance < 0 || maintenance >= 1) {
                throw new IllegalArgumentException("invalid leverage settings");
            }
            if (ladder != null && (ladder.length == 0 || Arrays.stream(ladder).anyMatch(f -> f <= 0 || f > 1))) {
                throw new IllegalArgumentException("a ladder needs at least one share, each in (0, 1]");
            }
        }

        public Settings(double initialCapital, double buyFraction, double maxExposure, double coreFraction,
                        double borrowApr, double maintenance) {
            this(initialCapital, buyFraction, maxExposure, coreFraction, borrowApr, maintenance, null);
        }

        double share(int number) {
            if (ladder == null) {
                return buyFraction;
            }
            return number >= 1 && number <= ladder.length ? ladder[number - 1] : 0;
        }
    }

    public record Outcome(double initialCapital, double equity, double maxDrawdownPct, double btc, double loan,
                          double fundingPaid, double maxExposureUsed, double avgExposure, int buys, int sells,
                          boolean liquidated, double minMarginRatio, double holdEquity, double holdMaxDrawdownPct) {
        public double returnPct() {
            return (equity / initialCapital - 1) * 100;
        }

        public double holdReturnPct() {
            return (holdEquity / initialCapital - 1) * 100;
        }
    }

    private final Settings settings;
    private final Path path;

    public LeveragedAccumulationSimulator(Settings settings, Path path) {
        this.settings = settings;
        this.path = path;
    }

    public Outcome run(List<Signal> allBuys, List<Signal> allSells, YearMonth from, YearMonth toExclusive) {
        return runNumbered(allBuys.stream().map(s -> new CompoundingSimulator.NumberedSignal(s, 1)).toList(), allSells,
                from, toExclusive);
    }

    public Outcome runNumbered(List<CompoundingSimulator.NumberedSignal> allBuys, List<Signal> allSells, YearMonth from,
                               YearMonth toExclusive) {
        long a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        List<CompoundingSimulator.NumberedSignal> buys = allBuys.stream()
                .filter(s -> s.signal().time().toEpochMilli() >= a && s.signal().time().toEpochMilli() < b)
                .sorted(Comparator.comparing(s -> s.signal().time())).toList();
        List<Signal> sells = sorted(allSells, a, b);
        int first = lowerBound(path.closeMs(), a + 1);
        int end = lowerBound(path.closeMs(), b + 1);

        double cash = settings.initialCapital();
        double btc = 0;
        double bought = 0;
        double funding = 0;
        double peak = cash;
        double maxDd = 0;
        double maxExp = 0;
        double expSum = 0;
        int marks = 0;
        int nBuys = 0;
        int nSells = 0;
        boolean liquidated = false;
        double minMargin = Double.POSITIVE_INFINITY;
        double holdBtc = Double.NaN;
        double holdPeak = 0;
        double holdMaxDd = 0;
        long prevClose = end > first ? path.openMs()[first] : a;
        int bi = 0;
        int si = 0;
        for (int i = first; i < end; i++) {
            long closeMs = path.closeMs()[i];
            double price = path.close()[i];
            if (cash < 0) {
                double interest = -cash * settings.borrowApr() * (closeMs - prevClose) / MS_PER_YEAR;
                cash -= interest;
                funding += interest;
            }
            prevClose = closeMs;
            if (!liquidated && btc > 0) {
                double low = path.low()[i];
                double positionAtLow = btc * low;
                minMargin = Math.min(minMargin, (cash + positionAtLow) / positionAtLow);
                if (settings.maintenance() > 0 && cash + positionAtLow <= settings.maintenance() * positionAtLow) {
                    cash += positionAtLow;
                    btc = 0;
                    liquidated = true;
                }
            }
            if (!liquidated) {
                boolean sellNow = false;
                double sellPrice = 0;
                while (si < sells.size() && sells.get(si).time().toEpochMilli() <= closeMs) {
                    sellNow = true;
                    sellPrice = sells.get(si++).price();
                }
                if (sellNow) {
                    double qty = Math.max(0, btc - bought * settings.coreFraction());
                    if (qty > 1e-12) {
                        btc -= qty;
                        cash += qty * sellPrice;
                        nSells++;
                    }
                }
                while (bi < buys.size() && buys.get(bi).signal().time().toEpochMilli() <= closeMs) {
                    CompoundingSimulator.NumberedSignal ns = buys.get(bi++);
                    double p = ns.signal().price();
                    double equity = cash + btc * p;
                    double share = settings.share(ns.number());
                    if (equity <= 0 || share == 0) {
                        continue;
                    }
                    double room = settings.maxExposure() * equity - btc * p;
                    double cost = Math.min(share * equity, room);
                    if (cost > 1e-9) {
                        cash -= cost;
                        btc += cost / p;
                        bought += cost / p;
                        nBuys++;
                    }
                }
            } else {
                // skip the signals of the candles after a liquidation
                while (si < sells.size() && sells.get(si).time().toEpochMilli() <= closeMs) {
                    si++;
                }
                while (bi < buys.size() && buys.get(bi).signal().time().toEpochMilli() <= closeMs) {
                    bi++;
                }
            }
            double equity = cash + btc * price;
            peak = Math.max(peak, equity);
            maxDd = Math.min(maxDd, peak <= 0 ? -1 : equity / peak - 1);
            if (equity > 0) {
                maxExp = Math.max(maxExp, btc * price / equity);
                expSum += btc * price / equity;
            }
            marks++;
            if (Double.isNaN(holdBtc)) {
                holdBtc = settings.initialCapital() / price;
            }
            double hold = holdBtc * price;
            holdPeak = Math.max(holdPeak, hold);
            holdMaxDd = Math.min(holdMaxDd, hold / holdPeak - 1);
        }
        double last = end > first ? path.close()[end - 1] : Double.NaN;
        return new Outcome(settings.initialCapital(), cash + btc * last, maxDd * 100, btc, Math.max(0, -cash), funding,
                maxExp, marks == 0 ? 0 : expSum / marks, nBuys, nSells, liquidated,
                minMargin == Double.POSITIVE_INFINITY ? Double.NaN : minMargin, holdBtc * last, holdMaxDd * 100);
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
}
