package pl.tradeengine.backtest;

import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Alert;
import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Outcome;
import pl.tradeengine.backtest.accumulation.AccumulationScorer;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.domain.indicator.WavetrendDivergenceDetector;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.Predicate;

/**
 * Bigger buys when the H4 trough is a bullish divergence ({@code docs/momentum-accumulation-research.md} 3.25): the
 * dry run's rule (buy H4 &gt; M15 &gt; M5 −60/−50, sell D1 &gt; M15 &gt; M5 +40/+40), and every buy within K H4
 * candles after a bullish divergence on H4 is confirmed buys twice. The divergence is the production one
 * ({@link WavetrendDivergenceDetector}: wt1, pivots 5/1, the second trough lower in price and higher in wt1, 2–100
 * candles apart), confirmed at the close of the candle after the trough, so only buys after that close count.
 *
 * <p>Filters on the divergence: any; the second trough below −60 (inside the buy zone); both troughs below −60
 * or −50. K = 1, 2, 3, 6, 12 H4 candles. Binance BTCUSDT M5 2017 → 2026-11.
 *
 * <ol>
 *   <li><b>Signals</b>, the five periods of the filter study (2018–22 never used for choosing): how the edge over DCA
 *       changes when the boosted buys are doubled, against doubling as many buys of the same period at random
 *       (1000 draws) — so a bigger spend alone does not count as an edge.</li>
 *   <li><b>Money</b>, the zone plan in the 29 windows of 18 months (part 3.18, base 30%): equity / hold with the
 *       boosted packets ×2, against 200 draws doubling as many random buys.</li>
 * </ol>
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDivergenceBacktest</pre>
 */
public class AccumulationDivergenceBacktest {

    static final double MULTIPLIER = 2;
    static final int SIGNAL_DRAWS = 1000;
    static final int MONEY_DRAWS = 200;
    static final long SEED = 20261213L;
    static final Duration H4 = Duration.ofHours(4);

    /** A bullish divergence confirmed at {@code confirmed} (close of the candle after the trough). */
    record Div(Instant confirmed, double osc, double previousOsc, int barsBetween) {}

    record Variant(String name, Predicate<Div> filter, int candles) {}

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length > 0 ? args[0] : "data/binance/btcusdt_m5.csv");
        AccumulationFilterBacktest.Data data = AccumulationFilterBacktest.load(file);
        List<Div> divergences = divergences(data.bars().get(Timeframe.H4));
        List<Alert> buys = AccumulationZoneFilterBacktest.buys(data, null);
        List<Alert> sales = AccumulationZoneFilterBacktest.sales(data);
        List<Alert> merged = AccumulationZoneFilterBacktest.merge(buys, sales);
        List<Bar> d1 = data.bars().get(Timeframe.D1);
        System.out.printf("dywergencje bycze H4: %d · zakupy: %d · sprzedaże: %d%n", divergences.size(), buys.size(), sales.size());

        List<Candle> sd1 = candles(CandleResampler.resample(data.m5(), Timeframe.D1));
        List<Candle> sh1 = candles(CandleResampler.resample(data.m5(), Timeframe.H1));
        AccumulationScorer scorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)), sd1, sh1);

        List<Variant> variants = new ArrayList<>();
        record F(String name, Predicate<Div> p) {}
        for (F f : List.of(new F("dowolna", d -> true), new F("2. dołek < −60", d -> d.osc() < -60),
                new F("oba < −60", d -> d.osc() < -60 && d.previousOsc() < -60), new F("oba < −50", d -> d.osc() < -50 && d.previousOsc() < -50))) {
            for (int k : new int[]{1, 2, 3, 6, 12}) {
                variants.add(new Variant(f.name() + ", " + k + " świec H4", f.p(), k));
            }
        }

        // the zone plan baseline, per window
        List<Instant[]> windows = windows();
        double[] classic = new double[windows.size()];
        double[] starts = new double[windows.size()];
        for (int w = 0; w < windows.size(); w++) {
            starts[w] = AccumulationZoneFilterBacktest.priceAt(d1, windows.get(w)[0]);
            Outcome o = AccumulationZoneFilterBacktest.run(d1, merged, windows.get(w)[0], windows.get(w)[1], starts[w], 0.3);
            classic[w] = o.equity() / o.hold();
        }
        double classicMean = Arrays.stream(classic).average().orElseThrow();

        StringBuilder csv = new StringBuilder("variant,divergences,boosted");
        AccumulationFilterBacktest.PERIODS.forEach(p -> csv.append(',').append(p.name()).append("_boosted,").append(p.name())
                .append("_diff_pp,").append(p.name()).append("_pctl"));
        csv.append(",fresh_diff_pp,zone_mean,zone_delta,zone_wins,zone_worst_delta,zone_pctl\n");
        System.out.printf(Locale.ROOT, "%nplan ze strefą, klasycznie: kapitał/hold średnio %.3f (29 okien)%n", classicMean);
        System.out.println("wariant                         | dyw. | ×2 zakupów | sygnały: zmiana przewagi nad DCA w pp (percentyl wobec losowego podwojenia) 2018-19 · 2020-21 · 2022 · 2023-24 · 2025-26 | nowe dane | plan ze strefą: kapitał/hold (zmiana) · lepszy w · najgorsza zmiana · percentyl");
        for (Variant v : variants) {
            List<Div> passing = divergences.stream().filter(v.filter()).toList();
            Set<Instant> boosted = boosted(buys, passing, v.candles());
            List<Signal> plain = buys.stream().map(a -> new Signal(a.time(), a.price())).toList();

            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%-31s | %4d | %4d       |", v.name(), passing.size(), boosted.size()));
            csv.append(String.format(Locale.ROOT, "%s,%d,%d", v.name().replace(",", ";"), passing.size(), boosted.size()));
            double freshSum = 0;
            for (int i = 0; i < AccumulationFilterBacktest.PERIODS.size(); i++) {
                var p = AccumulationFilterBacktest.PERIODS.get(i);
                List<Signal> inPeriod = plain.stream().filter(s -> inPeriod(s.time(), p)).toList();
                List<Signal> boostedInPeriod = inPeriod.stream().filter(s -> boosted.contains(s.time())).toList();
                double base = scorer.score(plain, p.from(), p.toExclusive()).edgePct();
                double diff = scorer.score(withDuplicates(plain, boostedInPeriod), p.from(), p.toExclusive()).edgePct() - base;
                int worse = 0;
                SplittableRandom rnd = new SplittableRandom(SEED + i);
                for (int k = 0; k < SIGNAL_DRAWS && !boostedInPeriod.isEmpty(); k++) {
                    List<Signal> pick = sample(inPeriod, boostedInPeriod.size(), rnd);
                    double r = scorer.score(withDuplicates(plain, pick), p.from(), p.toExclusive()).edgePct() - base;
                    if (r < diff) {
                        worse++;
                    }
                }
                double pctl = boostedInPeriod.isEmpty() ? Double.NaN : 100.0 * worse / SIGNAL_DRAWS;
                if (i < AccumulationFilterBacktest.FRESH) {
                    freshSum += diff;
                }
                line.append(String.format(Locale.ROOT, " %3d %+5.2f (%3.0f)", boostedInPeriod.size(), diff, pctl));
                csv.append(String.format(Locale.ROOT, ",%d,%.3f,%.1f", boostedInPeriod.size(), diff, pctl));
            }
            double fresh = freshSum / AccumulationFilterBacktest.FRESH;

            double[] ratio = zone(d1, merged, windows, starts, a -> a.buy() && boosted.contains(a.time()));
            double mean = Arrays.stream(ratio).average().orElseThrow();
            int wins = 0;
            double worst = Double.POSITIVE_INFINITY;
            for (int w = 0; w < ratio.length; w++) {
                wins += ratio[w] > classic[w] + 1e-9 ? 1 : 0;
                worst = Math.min(worst, ratio[w] - classic[w]);
            }
            // control: doubling as many random buys of the whole history
            SplittableRandom rnd = new SplittableRandom(SEED);
            int below = 0;
            for (int k = 0; k < MONEY_DRAWS; k++) {
                Set<Instant> pick = new HashSet<>();
                sample(buys, boosted.size(), rnd).forEach(a -> pick.add(a.time()));
                double m = Arrays.stream(zone(d1, merged, windows, starts, a -> a.buy() && pick.contains(a.time()))).average().orElseThrow();
                if (m < mean) {
                    below++;
                }
            }
            double zonePctl = 100.0 * below / MONEY_DRAWS;
            line.append(String.format(Locale.ROOT, " | %+5.2f | %.3f (%+.3f) · %2d/29 · %+.3f · %3.0f", fresh, mean, mean - classicMean, wins, worst, zonePctl));
            csv.append(String.format(Locale.ROOT, ",%.3f,%.4f,%.4f,%d,%.4f,%.1f%n", fresh, mean, mean - classicMean, wins, worst, zonePctl));
            System.out.println(line);
        }
        Path out = Path.of("output/btc_accumulation_divergence.csv");
        Files.writeString(out, csv);
        System.out.println("zapisano " + out);
    }

    /** Bullish divergences on the context candles, in time order. */
    static List<Div> divergences(List<Bar> h4) {
        WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        List<Div> out = new ArrayList<>();
        for (Bar b : h4) {
            detector.next(b.wt1(), b.high(), b.low()).filter(d -> d.direction() == Direction.LONG).ifPresent(d ->
                    out.add(new Div(b.closeTime().toInstant(), d.oscPivot(), d.oscPrevious(), d.barsBetween())));
        }
        return out;
    }

    /** Times of the buys within {@code candles} H4 candles after a confirmation (strictly after it). */
    static Set<Instant> boosted(List<Alert> buys, List<Div> divergences, int candles) {
        Set<Instant> out = new HashSet<>();
        Duration span = H4.multipliedBy(candles);
        for (Alert a : buys) {
            for (Div d : divergences) {
                if (a.time().isAfter(d.confirmed()) && !a.time().isAfter(d.confirmed().plus(span))) {
                    out.add(a.time());
                    break;
                }
            }
        }
        return out;
    }

    static double[] zone(List<Bar> d1, List<Alert> merged, List<Instant[]> windows, double[] starts, Predicate<Alert> doubled) {
        double[] r = new double[windows.size()];
        for (int w = 0; w < windows.size(); w++) {
            Outcome o = AccumulationZoneFilterBacktest.run(d1, merged, windows.get(w)[0], windows.get(w)[1], starts[w], 0.3,
                    a -> doubled.test(a) ? MULTIPLIER : 1);
            r[w] = o.equity() / o.hold();
        }
        return r;
    }

    static List<Instant[]> windows() {
        List<Instant[]> out = new ArrayList<>();
        for (LocalDate start = LocalDate.of(2018, 4, 1); !start.plusMonths(AccumulationZoneFilterBacktest.MONTHS).isAfter(LocalDate.of(2026, 11, 1));
             start = start.plusMonths(3)) {
            out.add(new Instant[]{start.atStartOfDay(ZoneOffset.UTC).toInstant(),
                    start.plusMonths(AccumulationZoneFilterBacktest.MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant()});
        }
        return out;
    }

    static List<Signal> withDuplicates(List<Signal> all, List<Signal> doubled) {
        List<Signal> out = new ArrayList<>(all);
        out.addAll(doubled);
        out.sort(java.util.Comparator.comparing(Signal::time));
        return out;
    }

    static <T> List<T> sample(List<T> from, int n, SplittableRandom rnd) {
        List<T> copy = new ArrayList<>(from);
        for (int i = 0; i < Math.min(n, copy.size()); i++) {
            int j = i + rnd.nextInt(copy.size() - i);
            T t = copy.get(i);
            copy.set(i, copy.get(j));
            copy.set(j, t);
        }
        return copy.subList(0, Math.min(n, copy.size()));
    }

    static boolean inPeriod(Instant t, AccumulationGridBacktest.PeriodDef p) {
        var ym = java.time.YearMonth.from(t.atZone(ZoneOffset.UTC));
        return !ym.isBefore(p.from()) && ym.isBefore(p.toExclusive());
    }

    private static List<Candle> candles(List<PriceCandle> list) {
        return list.stream().map(c -> new Candle(c.openTime().toInstant(), c.closeTime().toInstant(),
                c.high().doubleValue(), c.low().doubleValue(), c.close().doubleValue())).toList();
    }
}
