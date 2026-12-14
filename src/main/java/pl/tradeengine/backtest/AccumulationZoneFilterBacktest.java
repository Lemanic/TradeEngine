package pl.tradeengine.backtest;

import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * The bias filters of part 3.12 on the zone plan of part 3.11 ({@code docs/momentum-accumulation-research.md} 3.13):
 * real buy alerts (H4 &gt; M15 &gt; M5 −60/−50, with or without the bias) and real sale alerts (D1 &gt; M15 &gt; M5
 * +40/+40) of Binance BTCUSDT drive the dry run's own {@link AccumulationLedger}. The plan's levels are relative to
 * the price at the start of each window: zone end −40%, survival floor −60%, top-up at −30% (50k → 30k / 20k / 35k).
 * Windows start every quarter and run 18 months. Daily: funding, liquidation at the low, top-up at the close; alerts
 * in time order in between. Compared with holding: 500 USD at the start, 500 more where the plan's top-up comes.
 * With the argument {@code base} it compares base positions (0 / 20 / 30 / 50 / 100%) on the unfiltered alerts
 * instead (part 3.14).
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationZoneFilterBacktest [-Dexec.args=base]</pre>
 */
public class AccumulationZoneFilterBacktest {

    static final int MONTHS = 18;

    record Alert(Instant time, boolean buy, double price) {}

    record Outcome(double btc, double equity, double hold, double avgPrice, int buys, int sales, double maxDrawdown,
                   boolean liquidated, double minLiqDistance, boolean toppedUp) {}

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("anchored")) {
            anchored();
            return;
        }
        if (Arrays.asList(args).contains("waves")) {
            waves();
            return;
        }
        if (Arrays.asList(args).contains("pairs")) {
            pairs();
            return;
        }
        boolean baseMode = Arrays.asList(args).contains("base");
        Path file = Path.of(Arrays.stream(args).filter(a -> a.endsWith(".csv")).findFirst().orElse("data/binance/btcusdt_m5.csv"));
        AccumulationFilterBacktest.Data data = AccumulationFilterBacktest.load(file);
        List<Bar> d1 = data.bars().get(Timeframe.D1);
        List<Alert> sales = sales(data);
        String[] names;
        List<List<Alert>> alerts;
        double[] bases;
        if (baseMode) {
            names = new String[]{"baza 20%", "baza 0%", "baza 30%", "baza 50%", "baza 100%"};
            bases = new double[]{0.2, 0, 0.3, 0.5, 1.0};
            List<Alert> plain = merge(buys(data, null), sales);
            alerts = List.of(plain, plain, plain, plain, plain);
        } else {
            names = new String[]{"baza", "D1 < -25", "H12 < -25"};
            bases = new double[]{0.2, 0.2, 0.2};
            alerts = List.of(
                    merge(buys(data, null), sales),
                    merge(buys(data, AccumulationFilterBacktest.bias(data.bars().get(Timeframe.D1), -25, true, 1)), sales),
                    merge(buys(data, AccumulationFilterBacktest.bias(data.bars().get(Timeframe.H12), -25, true, 1)), sales));
        }

        System.out.printf("%-8s %-7s | %s%n", "start", "cena", String.join(" | ",
                Arrays.stream(names).map(n -> String.format("%-44s", n + ": BTC  kapitał/hold  zakupy  maxDD  likw.")).toList()));
        List<double[]> ratios = new ArrayList<>();
        List<double[]> btcs = new ArrayList<>();
        int[] wins = new int[names.length];
        int[] liquidations = new int[names.length];
        double[] closestLiq = new double[names.length];
        Arrays.fill(closestLiq, 1);
        for (LocalDate start = LocalDate.of(2018, 4, 1); !start.plusMonths(MONTHS).isAfter(LocalDate.of(2026, 11, 1));
             start = start.plusMonths(3)) {
            Instant from = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = start.plusMonths(MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant();
            double startPrice = priceAt(d1, from);
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%s %7.0f", start.toString().substring(0, 7), startPrice));
            double[] ratio = new double[names.length];
            double[] btc = new double[names.length];
            for (int v = 0; v < names.length; v++) {
                Outcome o = run(d1, alerts.get(v), from, to, startPrice, bases[v]);
                ratio[v] = o.equity() / o.hold();
                btc[v] = o.btc();
                liquidations[v] += o.liquidated() ? 1 : 0;
                closestLiq[v] = Math.min(closestLiq[v], o.liquidated() ? 0 : o.minLiqDistance());
                line.append(String.format(Locale.ROOT, " | %.4f  %5.0f/%5.0f (%4.2f)  %2d  %3.0f%%  %s",
                        o.btc(), o.equity(), o.hold(), ratio[v], o.buys(), o.maxDrawdown() * 100,
                        o.liquidated() ? "TAK" : (o.minLiqDistance() < 1 ? String.format(Locale.ROOT, "%2.0f%%", o.minLiqDistance() * 100) : " - ")));
            }
            for (int v = 1; v < names.length; v++) {
                wins[v] += ratio[v] > ratio[0] + 1e-9 ? 1 : 0;
            }
            ratios.add(ratio);
            btcs.add(btc);
            System.out.println(line);
        }
        System.out.println();
        for (int v = 0; v < names.length; v++) {
            final int i = v;
            double[] r = ratios.stream().mapToDouble(a -> a[i]).sorted().toArray();
            double meanBtcVsBase = btcs.stream().mapToDouble(a -> a[i] / a[0]).average().orElse(Double.NaN);
            System.out.printf(Locale.ROOT, "%-10s kapitał/hold: średnio %.3f, mediana %.3f, najgorzej %.3f, najlepiej %.3f · BTC vs pierwszy %.3f · lepszy od pierwszego w %d z %d okien · likwidacje %d · najbliżej likwidacji %.0f%%%n",
                    names[v], Arrays.stream(r).average().orElse(Double.NaN), r[r.length / 2], r[0], r[r.length - 1],
                    meanBtcVsBase, wins[v], r.length, liquidations[v], closestLiq[v] * 100);
        }
    }

    /**
     * Timeframe pairs (buy, sell) on the zone plan with a 30% base, same windows (part 3.18). Candles of any duration
     * built from Binance M5 like the timeframe grid, so M10 needs no app timeframe.
     */
    static void pairs() throws Exception {
        AccumulationTimeframeGridBacktest.SIM_FROM = java.time.ZonedDateTime.of(2017, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        var m5 = new pl.tradeengine.backtest.loader.HistoricalCandleLoader().loadFromCsv(Path.of("data/binance/btcusdt_m5.csv"),
                new pl.tradeengine.domain.model.Symbol("BTCUSD"), Timeframe.M5);
        java.util.Map<String, List<Bar>> bars = new java.util.HashMap<>();
        java.util.function.Function<String, List<Bar>> tf = name -> bars.computeIfAbsent(name,
                n -> AccumulationTimeframeGridBacktest.bars(m5, AccumulationTimeframeGridBacktest.TF.get(n)));
        record Pair(String name, String bc, String bw, String be, double bcb, double bwb,
                    String sc, String sw, String se, double scb, double swb) {}
        List<Pair> pairs = List.of(
                new Pair("obecna H4>M15>M5 / D1>M15>M5", "H4", "M15", "M5", -60, -50, "D1", "M15", "M5", -40, -40),
                new Pair("nowa H8>M10>M5 / H12>M10>M5", "H8", "M10", "M5", -50, -50, "H12", "M10", "M5", -50, -40),
                new Pair("tylko nowy zakup H8>M10>M5 / D1>M15>M5", "H8", "M10", "M5", -50, -50, "D1", "M15", "M5", -40, -40),
                new Pair("ostrożna H4>M10>M5 / D1>M10>M5", "H4", "M10", "M5", -60, -50, "D1", "M10", "M5", -40, -40));
        List<Bar> d1 = tf.apply("D1");
        List<List<Alert>> alerts = new ArrayList<>();
        for (Pair p : pairs) {
            var b = new MomentumAccumulationSimulator(new Config(p.bcb(), p.bwb(), 1, 3)).run(tf.apply(p.be()), tf.apply(p.bw()), tf.apply(p.bc()));
            var s = new MomentumAccumulationSimulator(new Config(p.scb(), p.swb(), 1, 3)).run(SignalMirror.bars(tf.apply(p.se())),
                    SignalMirror.bars(tf.apply(p.sw())), SignalMirror.bars(tf.apply(p.sc())));
            alerts.add(merge(b.buys().stream().map(x -> new Alert(x.time().toInstant(), true, x.price())).toList(),
                    s.buys().stream().map(x -> new Alert(x.time().toInstant(), false, 1 / x.price())).toList()));
        }
        int n = pairs.size();
        System.out.printf("%-8s %-7s | %s%n", "start", "cena", String.join(" | ", pairs.stream().map(p -> String.format("%-30s", p.name())).toList()));
        List<double[]> ratios = new ArrayList<>();
        List<double[]> btcs = new ArrayList<>();
        int[] wins = new int[n];
        double[] closest = new double[n];
        Arrays.fill(closest, 1);
        for (LocalDate start = LocalDate.of(2018, 4, 1); !start.plusMonths(MONTHS).isAfter(LocalDate.of(2026, 11, 1)); start = start.plusMonths(3)) {
            Instant from = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = start.plusMonths(MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant();
            double startPrice = priceAt(d1, from);
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%s %7.0f", start.toString().substring(0, 7), startPrice));
            double[] ratio = new double[n];
            double[] btc = new double[n];
            for (int v = 0; v < n; v++) {
                Outcome o = run(d1, alerts.get(v), from, to, startPrice, 0.3);
                ratio[v] = o.equity() / o.hold();
                btc[v] = o.btc();
                closest[v] = Math.min(closest[v], o.liquidated() ? 0 : o.minLiqDistance());
                line.append(String.format(Locale.ROOT, " | %.4f %5.0f/%5.0f (%4.2f) %2d zak.%s", o.btc(), o.equity(), o.hold(),
                        ratio[v], o.buys(), o.liquidated() ? " LIKW" : "    "));
            }
            for (int v = 1; v < n; v++) {
                wins[v] += ratio[v] > ratio[0] + 1e-9 ? 1 : 0;
            }
            ratios.add(ratio);
            btcs.add(btc);
            System.out.println(line);
        }
        System.out.println();
        for (int v = 0; v < n; v++) {
            final int i = v;
            double[] r = ratios.stream().mapToDouble(x -> x[i]).sorted().toArray();
            System.out.printf(Locale.ROOT, "%-42s kapitał/hold: średnio %.3f, mediana %.3f, najgorzej %.3f, najlepiej %.3f · BTC vs obecna %.3f (mediana %.3f) · lepsza od obecnej w %d z %d · najbliżej likwidacji %.0f%%%n",
                    pairs.get(v).name(), Arrays.stream(r).average().orElse(Double.NaN), r[r.length / 2], r[0], r[r.length - 1],
                    btcs.stream().mapToDouble(x -> x[i] / x[0]).average().orElse(Double.NaN),
                    btcs.stream().mapToDouble(x -> x[i] / x[0]).sorted().toArray()[btcs.size() / 2],
                    wins[v], r.length, closest[v] * 100);
        }
    }

    /**
     * „Limit of plays since the last TP” (part 3.20): after every executed sale a new wave may buy at most N times,
     * each buy an equal share of the cash left for the remaining plays, no leverage; then it waits. The next sale
     * alert closes the whole position — regardless of profit (FULL) or only in profit (PROFIT). Same alerts, windows
     * and deposits (500 + 500 at −30%) as the zone plan, which is shown alongside (base 30%).
     */
    static void waves() throws Exception {
        AccumulationFilterBacktest.Data data = AccumulationFilterBacktest.load(Path.of("data/binance/btcusdt_m5.csv"));
        List<Bar> d1 = data.bars().get(Timeframe.D1);
        List<Alert> alerts = merge(buys(data, null), sales(data));
        int[] plays = {3, 5, 8};
        double[] shares = {1.0, 0.5};
        List<String> names = new ArrayList<>(List.of("plan ze strefą (baza 30%)"));
        for (double share : shares) {
            for (int n : plays) {
                String what = share == 1 ? "zamknij " : "sprzedaj 50% ";
                names.add("N=" + n + " " + what + "zawsze");
                names.add("N=" + n + " " + what + "z zyskiem");
            }
        }
        int k = names.size();
        double[][] ratio = new double[29][];
        double[] dd = new double[k];
        int[] waves = new int[k];
        int[] lossWaves = new int[k];
        double[] waveResult = new double[k];
        int w = 0;
        for (LocalDate start = LocalDate.of(2018, 4, 1); !start.plusMonths(MONTHS).isAfter(LocalDate.of(2026, 11, 1)); start = start.plusMonths(3)) {
            Instant from = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = start.plusMonths(MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant();
            double startPrice = priceAt(d1, from);
            double[] r = new double[k];
            Outcome zone = run(d1, alerts, from, to, startPrice, 0.3);
            r[0] = zone.equity() / zone.hold();
            dd[0] = Math.max(dd[0], zone.maxDrawdown());
            int col = 1;
            for (double share : shares) for (int n : plays) {
                for (boolean always : new boolean[]{true, false}) {
                    double[] o = wave(d1, alerts, from, to, startPrice, n, always, share);
                    r[col] = o[0] / o[1];
                    dd[col] = Math.max(dd[col], o[2]);
                    waves[col] += (int) o[3];
                    lossWaves[col] += (int) o[4];
                    waveResult[col] += o[5];
                    col++;
                }
            }
            ratio[w++] = r;
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%s %7.0f |", start.toString().substring(0, 7), startPrice));
            for (double x : r) {
                line.append(String.format(Locale.ROOT, " %5.2f |", x));
            }
            if (w == 1) {
                System.out.println("kolumny: " + String.join(" | ", names));
            }
            System.out.println(line);
        }
        System.out.println();
        for (int c = 0; c < k; c++) {
            final int i = c;
            double[] x = Arrays.stream(ratio, 0, w).mapToDouble(a -> a[i]).sorted().toArray();
            long better = Arrays.stream(ratio, 0, w).filter(a -> a[i] > a[0] + 1e-9).count();
            System.out.printf(Locale.ROOT, "%-28s kapitał/hold: średnio %.3f, mediana %.3f, najgorzej %.3f, najlepiej %.3f · lepszy od planu w %d z %d · najgorsze obsunięcie %.0f%%%s%n",
                    names.get(c), Arrays.stream(x).average().orElse(Double.NaN), x[x.length / 2], x[0], x[x.length - 1], better, w, dd[c] * 100,
                    c == 0 ? "" : String.format(Locale.ROOT, " · zamkniętych fal %d, ze stratą %d%%, średnio %+.1f%% na falę",
                            waves[c], Math.round(100.0 * lossWaves[c] / Math.max(1, waves[c])), waveResult[c] / Math.max(1, waves[c]) * 100));
        }
    }

    /**
     * Waves anchored at their first buy signal (part 3.21): from it the wave's money is spread over the 2.5% levels so
     * that it is all in at −30% (no buys lower); it must survive −50%. Spot: no leverage. Leveraged: the floor budget
     * with the survival floor at −50% keeping 20% of the wave's equity there, cap 2x, funding and liquidation. The
     * first sale alert after the wave's buys sells {@code reduce} of all BTC and ends the wave; the next buy signal
     * anchors a new one.
     */
    static void anchored() throws Exception {
        AccumulationFilterBacktest.Data data = AccumulationFilterBacktest.load(Path.of("data/binance/btcusdt_m5.csv"));
        List<Bar> d1 = data.bars().get(Timeframe.D1);
        List<Alert> alerts = merge(buys(data, null), sales(data));
        record V(String name, boolean leveraged, double reduce, double allInAt) {}
        List<V> vs = List.of(new V("spot, all in -30%, TP -50%", false, 0.5, 0.7), new V("spot, all in -30%, TP -75%", false, 0.75, 0.7),
                new V("spot, all in -30%, TP -100%", false, 1.0, 0.7), new V("lewar 2x, all in -30%, TP -75%", true, 0.75, 0.7),
                new V("lewar 2x, all in -30%, TP -100%", true, 1.0, 0.7),
                new V("spot, all in -20%, TP -50%", false, 0.5, 0.8), new V("spot, all in -15%, TP -50%", false, 0.5, 0.85),
                new V("spot, all in -10%, TP -50%", false, 0.5, 0.9), new V("spot, all in -10%, TP -75%", false, 0.75, 0.9));
        List<String> names = new ArrayList<>(List.of("plan ze strefą (baza 30%)", "N=3, sprzedaj 50%"));
        vs.forEach(v -> names.add(v.name()));
        int k = names.size();
        List<double[]> ratios = new ArrayList<>();
        double[] dd = new double[k];
        double[] closest = new double[k];
        Arrays.fill(closest, 1);
        int[] liquidated = new int[k];
        System.out.println("kolumny: " + String.join(" | ", names));
        for (LocalDate start = LocalDate.of(2018, 4, 1); !start.plusMonths(MONTHS).isAfter(LocalDate.of(2026, 11, 1)); start = start.plusMonths(3)) {
            Instant from = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = start.plusMonths(MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant();
            double sp = priceAt(d1, from);
            double[] r = new double[k];
            Outcome zone = run(d1, alerts, from, to, sp, 0.3);
            r[0] = zone.equity() / zone.hold();
            dd[0] = Math.max(dd[0], zone.maxDrawdown());
            closest[0] = Math.min(closest[0], zone.minLiqDistance());
            double[] w3 = wave(d1, alerts, from, to, sp, 3, true, 0.5);
            r[1] = w3[0] / w3[1];
            dd[1] = Math.max(dd[1], w3[2]);
            for (int i = 0; i < vs.size(); i++) {
                double[] o = anchoredRun(d1, alerts, from, to, sp, vs.get(i).leveraged(), vs.get(i).reduce(), vs.get(i).allInAt());
                r[2 + i] = o[0] / o[1];
                dd[2 + i] = Math.max(dd[2 + i], o[2]);
                closest[2 + i] = Math.min(closest[2 + i], o[3]);
                liquidated[2 + i] += (int) o[4];
            }
            ratios.add(r);
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%s %7.0f |", start.toString().substring(0, 7), sp));
            for (double x : r) {
                line.append(String.format(Locale.ROOT, " %5.2f |", x));
            }
            System.out.println(line);
        }
        System.out.println();
        for (int c = 0; c < k; c++) {
            final int i = c;
            double[] x = ratios.stream().mapToDouble(a -> a[i]).sorted().toArray();
            long better = ratios.stream().filter(a -> a[i] > a[0] + 1e-9).count();
            System.out.printf(Locale.ROOT, "%-34s kapitał/hold: średnio %.3f, mediana %.3f, najgorzej %.3f, najlepiej %.3f · lepszy od planu w %d z %d · najgorsze obsunięcie %.0f%% · najbliżej likwidacji %s · likwidacje %d%n",
                    names.get(c), Arrays.stream(x).average().orElse(Double.NaN), x[x.length / 2], x[0], x[x.length - 1], better,
                    x.length, dd[c] * 100, c == 1 ? "—" : String.format(Locale.ROOT, "%.0f%%", closest[c] * 100), liquidated[c]);
        }
    }

    /** {equity at the end, hold, max drawdown, closest to liquidation (1 = never in debt), liquidated 0/1}. */
    static double[] anchoredRun(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start, boolean leveraged,
                                double reduce, double allInAt) {
        final double step = 0.025;
        final double mm = 0.0125;
        double cash = 500;
        double btc = 0;
        boolean toppedUp = false;
        double holdBtc = 500 / start;
        double peak = 500;
        double maxDd = 0;
        double closest = 1;
        boolean dead = false;
        // the wave: anchor price, its −30% target, −50% floor, the price the next buy counts levels from, equity at its start
        double anchor = Double.NaN;
        double ref = Double.NaN;
        double waveEquity = 0;
        boolean bought = false;
        int ai = 0;
        while (ai < alerts.size() && alerts.get(ai).time().isBefore(from)) {
            ai++;
        }
        for (Bar day : d1) {
            Instant close = day.closeTime().toInstant();
            if (close.isBefore(from) || !day.openTime().toInstant().isBefore(to) || dead) {
                continue;
            }
            while (ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                double p = a.price();
                if (!toppedUp && p <= start * 0.7) {
                    toppedUp = true;
                    cash += 500;
                    holdBtc += 500 / p;
                }
                if (a.buy()) {
                    if (Double.isNaN(anchor)) {
                        anchor = p;
                        ref = p / (1 - step);
                        waveEquity = cash + btc * p;
                    }
                    double target = anchor * allInAt;
                    double floor = anchor * 0.5;
                    if (p <= floor || p >= ref) {
                        continue;
                    }
                    double share = p > target ? Math.min(1, Math.log(p / ref) / Math.log(1 - step) / (Math.log(target / ref) / Math.log(1 - step))) : 1;
                    double usd;
                    if (leveraged) {
                        double equity = cash + btc * p;
                        double reserve = btc * p * 0.1095 * 30 / 365;
                        double room = cash + btc * floor - 0.2 * waveEquity - reserve;
                        usd = room > 0 ? Math.min(room * share * p / (p - floor), 2 * equity - btc * p) : 0;
                    } else {
                        usd = Math.max(0, cash) * share;
                    }
                    if (usd >= 10) {
                        cash -= usd;
                        btc += usd / p;
                        ref = p;
                        bought = true;
                    }
                } else if (bought && btc > 0) {
                    double qty = btc * reduce;
                    cash += qty * p;
                    btc -= qty;
                    anchor = Double.NaN;
                    bought = false;
                }
            }
            if (leveraged && btc > 0) {
                cash -= btc * day.close() * 0.1095 / 365;
                if (cash < 0) {
                    double liq = -cash / (btc * (1 - mm));
                    closest = Math.min(closest, (day.low() - liq) / day.low());
                    if (cash + btc * day.low() <= mm * btc * day.low()) {
                        dead = true;
                        cash = 0;
                        btc = 0;
                    }
                }
            }
            if (!toppedUp && day.close() <= start * 0.7) {
                toppedUp = true;
                cash += 500;
                holdBtc += 500 / day.close();
            }
            double equity = cash + btc * day.close();
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, 1 - Math.min(equity, cash + btc * day.low()) / peak);
        }
        double end = priceAt(d1, to.minusSeconds(1));
        return new double[]{cash + btc * end, holdBtc * end, maxDd, closest, dead ? 1 : 0};
    }

    /** {equity at the end, hold, max drawdown, closed waves, closed at a loss, sum of wave returns}. */
    static double[] wave(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start, int plays, boolean always,
                         double sellShare) {
        double cash = 500;
        double btc = 0;
        double cost = 0;
        int used = 0;
        boolean toppedUp = false;
        double holdBtc = 500 / start;
        double peak = 500;
        double maxDd = 0;
        int closed = 0;
        int losses = 0;
        double sum = 0;
        int ai = 0;
        while (ai < alerts.size() && alerts.get(ai).time().isBefore(from)) {
            ai++;
        }
        for (Bar day : d1) {
            Instant close = day.closeTime().toInstant();
            if (close.isBefore(from) || !day.openTime().toInstant().isBefore(to)) {
                continue;
            }
            while (ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                if (!toppedUp && a.price() <= start * 0.7) {
                    toppedUp = true;
                    cash += 500;
                    holdBtc += 500 / a.price();
                }
                if (a.buy()) {
                    if (used < plays && cash >= 10) {
                        double usd = cash / (plays - used);
                        cash -= usd;
                        btc += usd / a.price();
                        cost += usd;
                        used++;
                    }
                } else if (btc > 0 && used > 0 && (always || btc * a.price() > cost)) {
                    // once per wave (after buys of it): the share sold closes the wave, what stays is a core
                    // that later waves add to
                    double qty = btc * sellShare;
                    double soldCost = cost * sellShare;
                    double proceeds = qty * a.price();
                    closed++;
                    losses += proceeds < soldCost ? 1 : 0;
                    sum += proceeds / soldCost - 1;
                    cash += proceeds;
                    btc -= qty;
                    cost -= soldCost;
                    used = 0;
                }
            }
            if (!toppedUp && day.close() <= start * 0.7) {
                toppedUp = true;
                cash += 500;
                holdBtc += 500 / day.close();
            }
            double equity = cash + btc * day.close();
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, 1 - Math.min(equity, cash + btc * day.low()) / peak);
        }
        double end = priceAt(d1, to.minusSeconds(1));
        return new double[]{cash + btc * end, holdBtc * end, maxDd, closed, losses, sum};
    }

    static List<Alert> buys(AccumulationFilterBacktest.Data d, Function<Bar, AccumulationRule.Gate> gate) {
        var r = new MomentumAccumulationSimulator(AccumulationFilterBacktest.BASE).run(d.bars().get(Timeframe.M5),
                d.bars().get(Timeframe.M15), d.bars().get(Timeframe.H4), gate);
        return r.buys().stream().map(b -> new Alert(b.time().toInstant(), true, b.price())).toList();
    }

    static List<Alert> sales(AccumulationFilterBacktest.Data d) {
        var r = new MomentumAccumulationSimulator(new Config(-40, -40, 1, 3)).run(SignalMirror.bars(d.bars().get(Timeframe.M5)),
                SignalMirror.bars(d.bars().get(Timeframe.M15)), SignalMirror.bars(d.bars().get(Timeframe.D1)));
        return r.buys().stream().map(b -> new Alert(b.time().toInstant(), false, 1 / b.price())).toList();
    }

    static List<Alert> merge(List<Alert> buys, List<Alert> sales) {
        List<Alert> all = new ArrayList<>(buys);
        all.addAll(sales);
        // a sale first at the same instant, like the dry run
        all.sort(Comparator.comparing(Alert::time).thenComparing(a -> a.buy()));
        return all;
    }

    static Outcome run(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start, double base) {
        return run(d1, alerts, from, to, start, base, a -> 1);
    }

    /** As above, each buy's packet times {@code multiplier} (1 = the plan). */
    static Outcome run(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start, double base,
                       java.util.function.ToDoubleFunction<Alert> multiplier) {
        AccumulationLedger.Settings plan = new AccumulationLedger.Settings(500, start * 0.4, start * 0.6, 0.7, 2.0, base,
                2.5, 0.1095, 30, 0.0125, 10, List.of(new AccumulationLedger.TopUp(start * 0.7, 500)),
                AccumulationLedger.SellMode.REPAY_LOAN);
        AccumulationLedger ledger = new AccumulationLedger(plan, AccumulationLedger.State.start(500, from));
        double holdBtc = 500 / start;
        double topUpPrice = Double.NaN;
        int ai = 0;
        while (ai < alerts.size() && alerts.get(ai).time().isBefore(from)) {
            ai++;
        }
        double peak = 500;
        double maxDd = 0;
        double minLiqDistance = 1;
        int sales = 0;
        for (Bar day : d1) {
            Instant open = day.openTime().toInstant();
            Instant close = day.closeTime().toInstant();
            if (close.isBefore(from) || !open.isBefore(to)) {
                continue;
            }
            while (ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                if (ledger.state().liquidated()) {
                    continue;
                }
                if (a.buy()) {
                    if (ledger.topUp(a.price()).isPresent()) {
                        holdBtc += 500 / a.price();
                        topUpPrice = a.price();
                    }
                    ledger.buy(a.price(), a.time(), multiplier.applyAsDouble(a));
                } else if (ledger.sell(a.price(), a.time()).done()) {
                    sales++;
                }
            }
            ledger.accrueFunding(day.close(), Duration.ofDays(1));
            ledger.liquidateIfBelow(day.low(), close);
            if (!ledger.state().liquidated() && ledger.topUp(day.close()).isPresent()) {
                holdBtc += 500 / day.close();
                topUpPrice = day.close();
            }
            double liq = ledger.liquidationPrice();
            if (liq > 0) {
                minLiqDistance = Math.min(minLiqDistance, (day.low() - liq) / day.low());
            }
            double equity = ledger.snapshot(day.close()).equity();
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, 1 - equity / peak);
        }
        double end = priceAt(d1, to.minusSeconds(1));
        AccumulationLedger.State st = ledger.state();
        return new Outcome(st.btc(), ledger.snapshot(end).equity(), holdBtc * end,
                st.buys() == 0 ? Double.NaN : st.spentUsd() / st.btc(), st.buys(), sales, maxDd, st.liquidated(),
                minLiqDistance, !Double.isNaN(topUpPrice));
    }

    static double priceAt(List<Bar> d1, Instant t) {
        Bar last = d1.getFirst();
        for (Bar b : d1) {
            if (b.closeTime().toInstant().isAfter(t)) {
                break;
            }
            last = b;
        }
        return last.close();
    }
}
