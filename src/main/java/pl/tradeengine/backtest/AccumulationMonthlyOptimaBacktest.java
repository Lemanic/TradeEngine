package pl.tradeengine.backtest;

import pl.tradeengine.backtest.accumulation.AccumulationScorer;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.RandomBaseline;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Month by month, which thresholds near the best pair would have been best ({@code docs/momentum-accumulation-research.md}
 * 3.22): buying H8 &gt; M10 &gt; M5 around −50/−50 and selling H12 &gt; M10 &gt; M5 around +50/+40, ±15 in steps of 5
 * (49 combinations each side). Every combination is simulated once over the bull market 2022-07 → 2025-10, then
 * scored per month: the edge over DCA minus the median of 300 random signal sets of that month. Per month: the best
 * combination and the centre of the plateau (the mean of the top 10). Then whether the monthly optima follow a
 * pattern: how alike consecutive months are, and whether they move with the month's volatility or return.
 * Writes {@code output/btc_monthly_optima.json} for the chart.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationMonthlyOptimaBacktest</pre>
 */
public class AccumulationMonthlyOptimaBacktest {

    static final YearMonth FIRST = YearMonth.of(2022, 7);
    static final YearMonth LAST = YearMonth.of(2025, 10);
    static final int RUNS = 300;
    static final int TOP = 10;

    record Combo(double context, double window, List<Signal> signals) {}

    record Month(YearMonth month, double bestContext, double bestWindow, double bestScore, double centreContext,
                 double centreWindow, double baseScore, int baseSignals, double rankOfBase) {}

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h8 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(8));
        List<Bar> h12 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(12));
        List<PriceCandle> d1c = CandleResampler.resample(m5, Timeframe.D1);
        List<Candle> d1 = scorer(d1c);
        List<Candle> h1 = scorer(CandleResampler.resample(m5, Timeframe.H1));
        double[] closes = m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray();
        long[] times = m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray();

        AccumulationScorer buyScorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)), d1, h1);
        RandomBaseline buyRandom = new RandomBaseline(times, closes);
        AccumulationScorer sellScorer = new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)),
                SignalMirror.candles(d1), SignalMirror.candles(h1));
        RandomBaseline sellRandom = new RandomBaseline(times, SignalMirror.prices(closes));

        List<Combo> buys = new ArrayList<>();
        List<Combo> sells = new ArrayList<>();
        for (double c = -35; c >= -65; c -= 5) {
            for (double w = -35; w >= -65; w -= 5) {
                var r = new MomentumAccumulationSimulator(new Config(c, w, 1, 3)).run(e, m10, h8);
                buys.add(new Combo(c, w, r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList()));
            }
        }
        List<Bar> me = SignalMirror.bars(e);
        List<Bar> mw = SignalMirror.bars(m10);
        List<Bar> mc = SignalMirror.bars(h12);
        for (double c = -35; c >= -65; c -= 5) {
            for (double w = -25; w >= -55; w -= 5) {
                var r = new MomentumAccumulationSimulator(new Config(c, w, 1, 3)).run(me, mw, mc);
                sells.add(new Combo(c, w, r.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList()));
            }
        }
        List<Month> buyMonths = months(buys, buyScorer, buyRandom, -50, -50);
        List<Month> sellMonths = months(sells, sellScorer, sellRandom, -50, -40);

        // the month's market: return and volatility (stdev of daily returns, %)
        List<double[]> market = new ArrayList<>();
        StringBuilder json = new StringBuilder("{\"months\":[");
        for (int i = 0; i < buyMonths.size(); i++) {
            YearMonth ym = buyMonths.get(i).month();
            double[] mk = market(d1c, ym);
            market.add(mk);
            Month b = buyMonths.get(i);
            Month s = sellMonths.get(i);
            json.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT,
                    "{\"m\":\"%s\",\"close\":%.0f,\"ret\":%.2f,\"vol\":%.2f,"
                            + "\"bC\":%s,\"bW\":%s,\"bS\":%s,\"bCc\":%s,\"bWc\":%s,\"bBase\":%s,\"bN\":%d,\"bRank\":%s,"
                            + "\"sC\":%s,\"sW\":%s,\"sS\":%s,\"sCc\":%s,\"sWc\":%s,\"sBase\":%s,\"sN\":%d,\"sRank\":%s}",
                    ym, mk[2], mk[0], mk[1],
                    n(b.bestContext()), n(b.bestWindow()), n(b.bestScore()), n(b.centreContext()), n(b.centreWindow()), n(b.baseScore()), b.baseSignals(), n(b.rankOfBase()),
                    n(-s.bestContext()), n(-s.bestWindow()), n(s.bestScore()), n(-s.centreContext()), n(-s.centreWindow()), n(s.baseScore()), s.baseSignals(), n(s.rankOfBase())));
        }
        json.append("]}");
        Path out = Path.of("output/btc_monthly_optima.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, json);

        print("ZAKUP H8>M10>M5 (baza -50/-50)", buyMonths, market, 1);
        print("SPRZEDAŻ H12>M10>M5 (baza +50/+40, progi podane ze znakiem +)", sellMonths, market, -1);
        System.out.println("zapisano " + out);
    }

    static List<Month> months(List<Combo> combos, AccumulationScorer scorer, RandomBaseline random, double baseC, double baseW) {
        List<Month> out = new ArrayList<>();
        for (YearMonth ym = FIRST; !ym.isAfter(LAST); ym = ym.plusMonths(1)) {
            YearMonth next = ym.plusMonths(1);
            double[] score = new double[combos.size()];
            int baseIdx = -1;
            int baseSignals = 0;
            for (int i = 0; i < combos.size(); i++) {
                Combo c = combos.get(i);
                var s = scorer.score(c.signals(), ym, next);
                if (s.signals() < 1) {
                    score[i] = Double.NaN;
                } else {
                    double[] edges = random.edges(scorer, c.signals(), ym, next, RUNS, 20261212L);
                    score[i] = s.edgePct() - RandomBaseline.median(edges);
                }
                if (c.context() == baseC && c.window() == baseW) {
                    baseIdx = i;
                    baseSignals = s.signals();
                }
            }
            Integer[] order = new Integer[combos.size()];
            for (int i = 0; i < order.length; i++) {
                order[i] = i;
            }
            final double[] sc = score;
            Arrays.sort(order, Comparator.comparingDouble((Integer i) -> Double.isNaN(sc[i]) ? Double.NEGATIVE_INFINITY : sc[i]).reversed());
            long valid = Arrays.stream(score).filter(x -> !Double.isNaN(x)).count();
            if (valid < TOP) {
                out.add(new Month(ym, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                        baseIdx >= 0 ? score[baseIdx] : Double.NaN, baseSignals, Double.NaN));
                continue;
            }
            double cc = 0;
            double cw = 0;
            for (int k = 0; k < TOP; k++) {
                cc += combos.get(order[k]).context();
                cw += combos.get(order[k]).window();
            }
            int rank = 0;
            for (int k = 0; k < order.length; k++) {
                if (order[k] == baseIdx) {
                    rank = k;
                }
            }
            Combo best = combos.get(order[0]);
            out.add(new Month(ym, best.context(), best.window(), score[order[0]], cc / TOP, cw / TOP,
                    score[baseIdx], baseSignals, Double.isNaN(score[baseIdx]) ? Double.NaN : (double) rank / (valid - 1)));
        }
        return out;
    }

    static void print(String title, List<Month> months, List<double[]> market, int sign) {
        System.out.println("\n══ " + title + " ══");
        System.out.println("miesiąc | najlepsze     | wynik  | środek płaskowyżu | baza: wynik, sygnały, miejsce (0 = najlepsza, 1 = najgorsza) | zwrot mies. | zmienność");
        for (int i = 0; i < months.size(); i++) {
            Month m = months.get(i);
            System.out.printf(Locale.ROOT, "%s | %+4.0f / %+4.0f   | %+6.2f | %+6.1f / %+6.1f   | %+6.2f  %d  %.2f | %+6.1f%% | %.2f%%%n", m.month(),
                    sign * m.bestContext(), sign * m.bestWindow(), m.bestScore(), sign * m.centreContext(), sign * m.centreWindow(),
                    m.baseScore(), m.baseSignals(), m.rankOfBase(), market.get(i)[0], market.get(i)[1]);
        }
        double[] cc = months.stream().mapToDouble(Month::centreContext).toArray();
        double[] cw = months.stream().mapToDouble(Month::centreWindow).toArray();
        double[] bc = months.stream().mapToDouble(Month::bestContext).toArray();
        double[] ret = market.stream().mapToDouble(x -> x[0]).toArray();
        double[] vol = market.stream().mapToDouble(x -> x[1]).toArray();
        System.out.printf(Locale.ROOT, "autokorelacja z poprzednim miesiącem: najlepszy kontekst %.2f, środek kontekstu %.2f, środek okna %.2f%n",
                lag1(bc), lag1(cc), lag1(cw));
        System.out.printf(Locale.ROOT, "korelacja środka kontekstu ze zmiennością %.2f, ze zwrotem miesiąca %.2f; środka okna: %.2f / %.2f%n",
                corr(cc, vol), corr(cc, ret), corr(cw, vol), corr(cw, ret));
        double[] ranks = months.stream().mapToDouble(Month::rankOfBase).filter(x -> !Double.isNaN(x)).sorted().toArray();
        System.out.printf(Locale.ROOT, "baza w górnej ćwiartce w %d z %d miesięcy, mediana miejsca %.2f; średnio środek kontekstu %.1f (odch. %.1f), okna %.1f (odch. %.1f)%n",
                Arrays.stream(ranks).filter(x -> x <= 0.25).count(), ranks.length, ranks.length == 0 ? Double.NaN : ranks[ranks.length / 2],
                sign * mean(cc), sd(cc), sign * mean(cw), sd(cw));
    }

    /** {return %, volatility %, close} of the month from daily candles. */
    static double[] market(List<PriceCandle> d1, YearMonth ym) {
        List<Double> c = new ArrayList<>();
        double prev = Double.NaN;
        double first = Double.NaN;
        List<Double> rets = new ArrayList<>();
        for (PriceCandle k : d1) {
            YearMonth m = YearMonth.from(k.openTime());
            double close = k.close().doubleValue();
            if (m.equals(ym)) {
                if (Double.isNaN(first)) {
                    first = Double.isNaN(prev) ? k.open().doubleValue() : prev;
                }
                if (!Double.isNaN(prev)) {
                    rets.add(close / prev - 1);
                }
                c.add(close);
            }
            prev = close;
        }
        double last = c.getLast();
        double meanR = rets.stream().mapToDouble(x -> x).average().orElse(0);
        double var = rets.stream().mapToDouble(x -> (x - meanR) * (x - meanR)).average().orElse(0);
        return new double[]{(last / first - 1) * 100, Math.sqrt(var) * 100, last};
    }

    static double lag1(double[] x) {
        return corr(Arrays.copyOfRange(x, 0, x.length - 1), Arrays.copyOfRange(x, 1, x.length));
    }

    static double corr(double[] a, double[] b) {
        double sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
        int n = 0;
        for (int i = 0; i < a.length; i++) {
            if (Double.isNaN(a[i]) || Double.isNaN(b[i])) {
                continue;
            }
            sa += a[i];
            sb += b[i];
            saa += a[i] * a[i];
            sbb += b[i] * b[i];
            sab += a[i] * b[i];
            n++;
        }
        double cov = sab / n - sa / n * sb / n;
        return cov / Math.sqrt((saa / n - sa * sa / n / n) * (sbb / n - sb * sb / n / n));
    }

    static double mean(double[] x) {
        return Arrays.stream(x).filter(v -> !Double.isNaN(v)).average().orElse(Double.NaN);
    }

    static double sd(double[] x) {
        double m = mean(x);
        return Math.sqrt(Arrays.stream(x).filter(v -> !Double.isNaN(v)).map(v -> (v - m) * (v - m)).average().orElse(Double.NaN));
    }

    private static String n(double v) {
        return Double.isNaN(v) ? "null" : String.format(Locale.ROOT, "%.2f", v);
    }

    private static List<Candle> scorer(List<PriceCandle> list) {
        return list.stream().map(k -> new Candle(k.openTime().toInstant(), k.closeTime().toInstant(),
                k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }
}
