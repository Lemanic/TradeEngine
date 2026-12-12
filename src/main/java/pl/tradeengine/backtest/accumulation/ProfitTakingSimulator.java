package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * Accumulation with profit-taking, side by side with the same accumulation that never sells. Pure, no Spring.
 *
 * <p>The buy side is the scorer's budget model: {@code monthlyBudget} arrives at the start of every month,
 * each buy signal spends one packet of it (oldest money first), money that waited {@code sweepAfter} is
 * bought at that daily close, and what is left at the end of the period is bought at the last close. On
 * top of that:
 * <ul>
 *     <li>a <b>sell signal</b> sells {@code sellFraction} of the BTC held above the <b>runner</b>, at the signal
 *     price; the dollars go to a separate <b>proceeds</b> pot. The runner is {@code coreFraction} of all BTC
 *     bought so far and is never sold, so with a core of 0.5 at most half of what was accumulated can ever
 *     be out of the market;</li>
 *     <li>every <b>buy signal</b> also spends {@code reinvestShare} of the proceeds pot — profits wait for the
 *     next dip instead of being swept, so selling high and buying back lower shows up as more BTC.</li>
 * </ul>
 * The comparison run gets exactly the same buy signals and budget, and no sells. Equity is BTC at the last
 * daily close plus proceeds still in cash.
 */
public final class ProfitTakingSimulator {

    public record Settings(double monthlyBudget, int packetsPerMonth, Duration sweepAfter, double sellFraction,
                           double reinvestShare, double coreFraction) {
        public Settings {
            if (monthlyBudget <= 0 || packetsPerMonth < 1 || sweepAfter.isNegative()) {
                throw new IllegalArgumentException("need a positive budget, at least one packet, a non-negative sweep age");
            }
            if (sellFraction < 0 || sellFraction > 1 || reinvestShare < 0 || reinvestShare > 1
                    || coreFraction < 0 || coreFraction > 1) {
                throw new IllegalArgumentException("sellFraction, reinvestShare and coreFraction must be within [0, 1]");
            }
        }
    }

    /** {@code holdEquity}/{@code holdBtc}: the same buys and budget, never selling. */
    public record Outcome(double equity, double btc, double cash, double invested, double finalPrice,
                          double holdEquity, double holdBtc, int sells, double soldUsd, double soldBtc,
                          double reinvestedUsd) {

        /** How much more (or less) the whole portfolio is worth than accumulating without selling, in %. */
        public double vsHoldPct() {
            return (equity / holdEquity - 1) * 100;
        }

        /** Equity counted in BTC at the last price, against the BTC the no-selling run holds, in %. */
        public double btcEquivalentVsHoldPct() {
            return (equity / finalPrice / holdBtc - 1) * 100;
        }

        public double avgSellPrice() {
            return soldBtc == 0 ? Double.NaN : soldUsd / soldBtc;
        }
    }

    private final Settings settings;
    private final List<Candle> daily;

    public ProfitTakingSimulator(Settings settings, List<Candle> daily) {
        this.settings = settings;
        this.daily = List.copyOf(daily);
    }

    public Outcome run(List<Signal> allBuys, List<Signal> allSells, YearMonth from, YearMonth toExclusive) {
        Instant a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<Candle> days = daily.stream().filter(d -> !d.open().isBefore(a) && d.open().isBefore(b)).toList();
        List<Event> events = new ArrayList<>();
        allBuys.stream().filter(s -> within(s, a, b)).forEach(s -> events.add(new Event(s, true)));
        allSells.stream().filter(s -> within(s, a, b)).forEach(s -> events.add(new Event(s, false)));
        // At the same instant a sale goes first: its dollars can then be reinvested by the buy.
        events.sort(Comparator.comparing((Event e) -> e.signal().time()).thenComparing(Event::buy));

        Book trading = new Book();
        Book hold = new Book();
        Deque<double[]> tradingCash = new ArrayDeque<>();   // {arrivedEpochMs, amountLeft}
        Deque<double[]> holdCash = new ArrayDeque<>();
        YearMonth month = null;
        int next = 0;
        double packet = settings.monthlyBudget() / settings.packetsPerMonth();
        for (Candle day : days) {
            YearMonth m = YearMonth.from(day.open().atZone(ZoneOffset.UTC));
            if (!m.equals(month)) {
                month = m;
                long arrived = m.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
                tradingCash.addLast(new double[]{arrived, settings.monthlyBudget()});
                holdCash.addLast(new double[]{arrived, settings.monthlyBudget()});
                trading.invested += settings.monthlyBudget();
                hold.invested += settings.monthlyBudget();
            }
            while (next < events.size() && !events.get(next).signal().time().isAfter(day.close())) {
                Event e = events.get(next++);
                double price = e.signal().price();
                if (e.buy()) {
                    trading.buy(spend(tradingCash, packet), price);
                    double reinvest = trading.proceeds * settings.reinvestShare();
                    trading.proceeds -= reinvest;
                    trading.reinvested += reinvest;
                    trading.buy(reinvest, price);
                    hold.buy(spend(holdCash, packet), price);
                } else {
                    double qty = Math.max(0, trading.btc - trading.bought * settings.coreFraction()) * settings.sellFraction();
                    if (qty > 0) {
                        trading.btc -= qty;
                        trading.proceeds += qty * price;
                        trading.soldUsd += qty * price;
                        trading.soldBtc += qty;
                        trading.sells++;
                    }
                }
            }
            long cutoff = day.close().minus(settings.sweepAfter()).toEpochMilli();
            trading.buy(sweep(tradingCash, cutoff), day.closePrice());
            hold.buy(sweep(holdCash, cutoff), day.closePrice());
        }
        if (days.isEmpty()) {
            return new Outcome(0, 0, 0, 0, Double.NaN, 0, 0, 0, 0, 0, 0);
        }
        double last = days.getLast().closePrice();
        trading.buy(sweep(tradingCash, Long.MAX_VALUE), last);
        hold.buy(sweep(holdCash, Long.MAX_VALUE), last);
        return new Outcome(trading.btc * last + trading.proceeds, trading.btc, trading.proceeds, trading.invested, last,
                hold.btc * last, hold.btc, trading.sells, trading.soldUsd, trading.soldBtc, trading.reinvested);
    }

    private record Event(Signal signal, boolean buy) {}

    private static final class Book {
        double btc;
        double proceeds;
        double invested;
        double soldUsd;
        double soldBtc;
        double reinvested;
        double bought;
        int sells;

        void buy(double usd, double price) {
            if (usd > 0) {
                btc += usd / price;
                bought += usd / price;
            }
        }
    }

    private static boolean within(Signal s, Instant a, Instant b) {
        return !s.time().isBefore(a) && s.time().isBefore(b);
    }

    private static double spend(Deque<double[]> cash, double amount) {
        double spent = 0;
        while (spent < amount && !cash.isEmpty()) {
            double[] t = cash.peekFirst();
            double take = Math.min(t[1], amount - spent);
            t[1] -= take;
            spent += take;
            if (t[1] <= 1e-9) {
                cash.pollFirst();
            }
        }
        return spent;
    }

    private static double sweep(Deque<double[]> cash, long cutoffEpochMs) {
        double swept = 0;
        while (!cash.isEmpty() && cash.peekFirst()[0] <= cutoffEpochMs) {
            swept += cash.pollFirst()[1];
        }
        return swept;
    }
}
