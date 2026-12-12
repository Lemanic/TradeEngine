package pl.tradeengine.backtest.accumulation;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Scores accumulation signals against plain DCA with the same money — the yardstick for comparing
 * strategies that only buy. Pure, no Spring.
 *
 * <p><b>Budget model</b> (the main score): at the start of every month {@code monthlyBudget} comes in.
 * Each signal buys one packet ({@code monthlyBudget / packetsPerMonth}, or whatever cash is left) at the
 * signal price, spending the oldest money first. Money that waited {@code sweepAfter} is bought at the
 * daily close that crosses that age, and whatever is left when the period ends is bought at its last
 * daily close — so every variant spends everything and is judged on the quality of its entries, while a
 * variant that signals rarely pays the sweep prices. <b>DCA</b> spends each month's budget evenly on
 * that month's daily closes. {@code edgePct = dcaAvgPrice / avgPrice − 1}: positive means more BTC for
 * the same money.
 *
 * <p><b>Timing</b>, per signal and only where the data reaches far enough: where the price sits in the
 * low–high range of the next 7 and 30 days (0 = the very bottom), the worst drop within 30 days, and
 * the return after 7/30/90 days minus the average return of all daily closes of the period over the
 * same horizon (so a bull market does not flatter every variant). Forward windows start at the first
 * hourly candle opening at or after the signal.
 */
public final class AccumulationScorer {

    public record Settings(double monthlyBudget, int packetsPerMonth, Duration sweepAfter) {
        public Settings {
            if (monthlyBudget <= 0 || packetsPerMonth < 1 || sweepAfter.isNegative()) {
                throw new IllegalArgumentException("need a positive budget, at least one packet, a non-negative sweep age");
            }
        }

        double packet() {
            return monthlyBudget / packetsPerMonth;
        }
    }

    /** A buy signal: when and at what price. */
    public record Signal(Instant time, double price) {}

    /** One closed candle: open/close time and high/low/close. Daily candles drive DCA and sweeps. */
    public record Candle(Instant open, Instant close, double high, double low, double closePrice) {}

    public record Score(double edgePct, double avgPrice, double dcaAvgPrice, double sweptPct, int signals,
                        int missedSignals, Map<Integer, Double> edgePctByYear,
                        double position7Pct, double position30Pct, double drawdown30Pct,
                        double excess7Pct, double excess30Pct, double excess90Pct) {}

    private static final Duration HOUR = Duration.ofHours(1);

    private final Settings settings;
    private final List<Candle> daily;
    private final long[] hourOpen;
    private final double[] hourHigh;
    private final double[] hourLow;
    private final double[] hourClose;

    /** {@code daily} and {@code hourly} sorted by time; hourly only feeds the timing measures. */
    public AccumulationScorer(Settings settings, List<Candle> daily, List<Candle> hourly) {
        this.settings = settings;
        this.daily = List.copyOf(daily);
        int n = hourly.size();
        hourOpen = new long[n];
        hourHigh = new double[n];
        hourLow = new double[n];
        hourClose = new double[n];
        for (int i = 0; i < n; i++) {
            Candle c = hourly.get(i);
            hourOpen[i] = c.open().toEpochMilli();
            hourHigh[i] = c.high();
            hourLow[i] = c.low();
            hourClose[i] = c.closePrice();
        }
    }

    /** Full score of the signals inside {@code [from, toExclusive)}; signals outside are ignored. */
    public Score score(List<Signal> allSignals, YearMonth from, YearMonth toExclusive) {
        List<Signal> signals = within(allSignals, from, toExclusive);
        Period p = period(from, toExclusive);
        List<Candle> days = p.days();
        Budget strategy = runBudget(signals, days);
        Budget dca = p.dca();

        Map<Integer, Double> byYear = new TreeMap<>();
        for (Integer year : dca.usdByYear.keySet()) {
            double s = strategy.avgPrice(year);
            double d = dca.avgPrice(year);
            byYear.put(year, Double.isNaN(s) ? Double.NaN : (d / s - 1) * 100);
        }

        double[] pos7 = new double[signals.size()];
        double[] pos30 = new double[signals.size()];
        double[] dd30 = new double[signals.size()];
        double[] r7 = new double[signals.size()];
        double[] r30 = new double[signals.size()];
        double[] r90 = new double[signals.size()];
        for (int i = 0; i < signals.size(); i++) {
            Signal s = signals.get(i);
            Window w7 = window(s.time(), Duration.ofDays(7), s.price());
            Window w30 = window(s.time(), Duration.ofDays(30), s.price());
            Window w90 = window(s.time(), Duration.ofDays(90), s.price());
            pos7[i] = w7 == null ? Double.NaN : w7.position(s.price());
            pos30[i] = w30 == null ? Double.NaN : w30.position(s.price());
            dd30[i] = w30 == null ? Double.NaN : (w30.low / s.price() - 1) * 100;
            r7[i] = w7 == null ? Double.NaN : (w7.lastClose / s.price() - 1) * 100;
            r30[i] = w30 == null ? Double.NaN : (w30.lastClose / s.price() - 1) * 100;
            r90[i] = w90 == null ? Double.NaN : (w90.lastClose / s.price() - 1) * 100;
        }

        return new Score(edge(strategy, dca), strategy.avgPrice(), dca.avgPrice(),
                strategy.usd == 0 ? Double.NaN : strategy.sweptUsd / strategy.usd * 100,
                signals.size(), strategy.missed, byYear,
                mean(pos7) * 100, mean(pos30) * 100, mean(dd30),
                mean(r7) - p.market7(), mean(r30) - p.market30(), mean(r90) - p.market90());
    }

    /** Only the main score — the fast path for the random baseline. */
    public double edgePct(List<Signal> allSignals, YearMonth from, YearMonth toExclusive) {
        Period p = period(from, toExclusive);
        return edge(runBudget(within(allSignals, from, toExclusive), p.days()), p.dca());
    }

    /** Everything about a period that does not depend on the signals, computed once. */
    private record Period(List<Candle> days, Budget dca, double market7, double market30, double market90) {}

    private final Map<String, Period> periods = new java.util.HashMap<>();

    private Period period(YearMonth from, YearMonth toExclusive) {
        return periods.computeIfAbsent(from + "/" + toExclusive, k -> {
            List<Candle> days = daysOf(from, toExclusive);
            return new Period(days, runDca(days), marketReturn(days, Duration.ofDays(7)),
                    marketReturn(days, Duration.ofDays(30)), marketReturn(days, Duration.ofDays(90)));
        });
    }

    private static double edge(Budget strategy, Budget dca) {
        return (dca.avgPrice() / strategy.avgPrice() - 1) * 100;
    }

    // ── budget ──

    private record Tranche(Instant arrived, double[] left) {}

    private static final class Budget {
        double usd;
        double btc;
        double sweptUsd;
        int missed;
        final Map<Integer, Double> usdByYear = new TreeMap<>();
        final Map<Integer, Double> btcByYear = new TreeMap<>();

        /** {@code time} only picks the year: a daily close counts in the year of its candle. */
        void buy(Instant time, double amount, double price, boolean sweep) {
            if (amount <= 0) {
                return;
            }
            usd += amount;
            btc += amount / price;
            if (sweep) {
                sweptUsd += amount;
            }
            int year = time.atZone(ZoneOffset.UTC).getYear();
            usdByYear.merge(year, amount, Double::sum);
            btcByYear.merge(year, amount / price, Double::sum);
        }

        double avgPrice() {
            return btc == 0 ? Double.NaN : usd / btc;
        }

        double avgPrice(int year) {
            Double b = btcByYear.get(year);
            return b == null || b == 0 ? Double.NaN : usdByYear.get(year) / b;
        }
    }

    private Budget runBudget(List<Signal> signals, List<Candle> days) {
        Budget budget = new Budget();
        Deque<Tranche> cash = new ArrayDeque<>();
        YearMonth month = null;
        int next = 0;
        for (Candle day : days) {
            YearMonth m = YearMonth.from(day.open().atZone(ZoneOffset.UTC));
            if (!m.equals(month)) {
                month = m;
                cash.addLast(new Tranche(m.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant(),
                        new double[]{settings.monthlyBudget()}));
            }
            while (next < signals.size() && !signals.get(next).time().isAfter(day.close())) {
                Signal s = signals.get(next++);
                double spent = spend(cash, settings.packet());
                if (spent == 0) {
                    budget.missed++;
                }
                budget.buy(s.time(), spent, s.price(), false);
            }
            Instant cutoff = day.close().minus(settings.sweepAfter());
            double swept = 0;
            while (!cash.isEmpty() && !cash.peekFirst().arrived().isAfter(cutoff)) {
                swept += cash.pollFirst().left()[0];
            }
            budget.buy(day.open(), swept, day.closePrice(), true);
        }
        if (!days.isEmpty()) {
            Candle last = days.getLast();
            budget.buy(last.open(), spend(cash, Double.POSITIVE_INFINITY), last.closePrice(), true);
        }
        return budget;
    }

    /** Spends up to {@code amount}, oldest money first; returns what was spent. */
    private static double spend(Deque<Tranche> cash, double amount) {
        double spent = 0;
        while (spent < amount && !cash.isEmpty()) {
            double[] left = cash.peekFirst().left();
            double take = Math.min(left[0], amount - spent);
            left[0] -= take;
            spent += take;
            if (left[0] <= 1e-9) {
                cash.pollFirst();
            }
        }
        return spent;
    }

    private Budget runDca(List<Candle> days) {
        Map<YearMonth, Integer> daysInMonth = new TreeMap<>();
        for (Candle d : days) {
            daysInMonth.merge(YearMonth.from(d.open().atZone(ZoneOffset.UTC)), 1, Integer::sum);
        }
        Budget dca = new Budget();
        for (Candle d : days) {
            int n = daysInMonth.get(YearMonth.from(d.open().atZone(ZoneOffset.UTC)));
            dca.buy(d.open(), settings.monthlyBudget() / n, d.closePrice(), false);
        }
        return dca;
    }

    // ── timing ──

    private record Window(double low, double high, double lastClose) {
        double position(double price) {
            double lo = Math.min(low, price);
            double hi = Math.max(high, price);
            return hi == lo ? 0.5 : (price - lo) / (hi - lo);
        }
    }

    /** Hourly candles opening in {@code [time, time + length)}; {@code null} when the data ends earlier. */
    private Window window(Instant time, Duration length, double price) {
        long start = time.toEpochMilli();
        long end = start + length.toMillis();
        if (hourOpen.length == 0 || hourOpen[hourOpen.length - 1] + HOUR.toMillis() < end) {
            return null;
        }
        int i = firstAtOrAfter(start);
        double low = price;
        double high = price;
        double lastClose = Double.NaN;
        for (; i < hourOpen.length && hourOpen[i] + HOUR.toMillis() <= end; i++) {
            low = Math.min(low, hourLow[i]);
            high = Math.max(high, hourHigh[i]);
            lastClose = hourClose[i];
        }
        return Double.isNaN(lastClose) ? null : new Window(low, high, lastClose);
    }

    private int firstAtOrAfter(long time) {
        int lo = 0;
        int hi = hourOpen.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (hourOpen[mid] < time) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private double marketReturn(List<Candle> days, Duration horizon) {
        double[] r = new double[days.size()];
        for (int i = 0; i < days.size(); i++) {
            Candle d = days.get(i);
            Window w = window(d.close(), horizon, d.closePrice());
            r[i] = w == null ? Double.NaN : (w.lastClose / d.closePrice() - 1) * 100;
        }
        return mean(r);
    }

    // ── helpers ──

    private List<Candle> daysOf(YearMonth from, YearMonth toExclusive) {
        Instant a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return daily.stream().filter(d -> !d.open().isBefore(a) && d.open().isBefore(b)).toList();
    }

    private static List<Signal> within(List<Signal> signals, YearMonth from, YearMonth toExclusive) {
        Instant a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<Signal> out = new ArrayList<>();
        for (Signal s : signals) {
            if (!s.time().isBefore(a) && s.time().isBefore(b)) {
                out.add(s);
            }
        }
        out.sort(Comparator.comparing(Signal::time));
        return out;
    }

    private static double mean(double[] values) {
        double sum = 0;
        int n = 0;
        for (double v : values) {
            if (!Double.isNaN(v)) {
                sum += v;
                n++;
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }
}
