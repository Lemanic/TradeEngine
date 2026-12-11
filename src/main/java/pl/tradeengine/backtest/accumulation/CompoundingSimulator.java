package pl.tradeengine.backtest.accumulation;

import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * One pot of capital rotated between dollars and BTC, sized in percent so it compounds — the question „what
 * would {@code initialCapital} have become”, with no monthly deposits. Pure, no Spring.
 *
 * <ul>
 *     <li>a <b>buy signal</b> spends {@code buyFraction} of the cash in hand — or, with a {@code ladder}, the
 *     share for its number within the cycle ({@code ladder[0]} for the first buy, {@code ladder[1]} for the
 *     second…), and buys past the end of the ladder are skipped: a zone of {@code ladder.length} buys;</li>
 *     <li>a <b>sell signal</b> sells {@code sellFraction} of the BTC held above the <b>runner</b>
 *     ({@code coreFraction} of all BTC bought so far, never sold); the dollars rejoin the same cash.</li>
 * </ul>
 * Two comparisons run alongside: <b>buy and hold</b> (everything bought at the first daily close of the period)
 * and <b>buying only</b> (the same buy signals and sizing, never selling). Equity is marked at every daily close
 * for the maximum drawdown.
 */
public final class CompoundingSimulator {

    public record Settings(double initialCapital, double buyFraction, double sellFraction, double coreFraction,
                           double[] ladder) {
        public Settings {
            if (initialCapital <= 0 || buyFraction <= 0 || buyFraction > 1 || sellFraction < 0 || sellFraction > 1
                    || coreFraction < 0 || coreFraction > 1) {
                throw new IllegalArgumentException("need positive capital, buyFraction in (0, 1], sellFraction and "
                        + "coreFraction in [0, 1]");
            }
            if (ladder != null && (ladder.length == 0 || java.util.Arrays.stream(ladder).anyMatch(f -> f <= 0 || f > 1))) {
                throw new IllegalArgumentException("a ladder needs at least one share, each in (0, 1]");
            }
        }

        public Settings(double initialCapital, double buyFraction, double sellFraction) {
            this(initialCapital, buyFraction, sellFraction, 0, null);
        }

        /** The share of cash the {@code number}-th buy of a cycle spends; 0 = skip it. */
        double share(int number) {
            if (ladder == null) {
                return buyFraction;
            }
            return number >= 1 && number <= ladder.length ? ladder[number - 1] : 0;
        }
    }

    /** A buy signal with its number within its cycle (1 = the first buy of the cycle). */
    public record NumberedSignal(Signal signal, int number) {}

    /** One run's end state; {@code maxDrawdownPct} is negative or zero. */
    public record Book(double equity, double btc, double cash, double maxDrawdownPct) {
        public double returnPct(double initial) {
            return (equity / initial - 1) * 100;
        }
    }

    public record Outcome(Book trading, Book buyingOnly, Book buyAndHold, int buys, int sells, double initialCapital) {}

    private final Settings settings;
    private final List<Candle> daily;

    public CompoundingSimulator(Settings settings, List<Candle> daily) {
        this.settings = settings;
        this.daily = List.copyOf(daily);
    }

    /** Every buy treated as the first of its cycle — enough when there is no ladder. */
    public Outcome run(List<Signal> allBuys, List<Signal> allSells, YearMonth from, YearMonth toExclusive) {
        return runNumbered(allBuys.stream().map(s -> new NumberedSignal(s, 1)).toList(), allSells, from, toExclusive);
    }

    public Outcome runNumbered(List<NumberedSignal> allBuys, List<Signal> allSells, YearMonth from, YearMonth toExclusive) {
        Instant a = from.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant b = toExclusive.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<Candle> days = daily.stream().filter(d -> !d.open().isBefore(a) && d.open().isBefore(b)).toList();
        List<Event> events = new ArrayList<>();
        allBuys.stream().filter(s -> within(s.signal(), a, b)).forEach(s -> events.add(new Event(s.signal(), true, s.number())));
        allSells.stream().filter(s -> within(s, a, b)).forEach(s -> events.add(new Event(s, false, 0)));
        events.sort(Comparator.comparing((Event e) -> e.signal().time()).thenComparing(Event::buy));

        double capital = settings.initialCapital();
        Pot trading = new Pot(capital);
        Pot buyingOnly = new Pot(capital);
        Pot hold = new Pot(capital);
        int buys = 0;
        int sells = 0;
        int next = 0;
        for (int i = 0; i < days.size(); i++) {
            Candle day = days.get(i);
            if (i == 0) {
                hold.btc = hold.cash / day.closePrice();
                hold.cash = 0;
            }
            while (next < events.size() && !events.get(next).signal().time().isAfter(day.close())) {
                Event e = events.get(next++);
                double price = e.signal().price();
                if (e.buy()) {
                    double share = settings.share(e.number());
                    if (share > 0) {
                        trading.buy(trading.cash * share, price);
                        buyingOnly.buy(buyingOnly.cash * share, price);
                        buys++;
                    }
                } else if (trading.btc > 0 && settings.sellFraction() > 0) {
                    double qty = Math.max(0, trading.btc - trading.bought * settings.coreFraction()) * settings.sellFraction();
                    if (qty > 1e-12) {
                        trading.btc -= qty;
                        trading.cash += qty * price;
                        sells++;
                    }
                }
            }
            trading.mark(day.closePrice());
            buyingOnly.mark(day.closePrice());
            hold.mark(day.closePrice());
        }
        double last = days.isEmpty() ? Double.NaN : days.getLast().closePrice();
        return new Outcome(trading.book(last), buyingOnly.book(last), hold.book(last), buys, sells, capital);
    }

    private record Event(Signal signal, boolean buy, int number) {}

    private static final class Pot {
        double cash;
        double btc;
        double bought;
        double peak;
        double maxDrawdown;

        Pot(double cash) {
            this.cash = cash;
            this.peak = cash;
        }

        void buy(double usd, double price) {
            if (usd > 0) {
                cash -= usd;
                btc += usd / price;
                bought += usd / price;
            }
        }

        void mark(double price) {
            double equity = cash + btc * price;
            peak = Math.max(peak, equity);
            maxDrawdown = Math.min(maxDrawdown, equity / peak - 1);
        }

        Book book(double price) {
            return new Book(cash + btc * price, btc, cash, maxDrawdown * 100);
        }
    }

    private static boolean within(Signal s, Instant a, Instant b) {
        return !s.time().isBefore(a) && s.time().isBefore(b);
    }
}
