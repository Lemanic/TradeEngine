package pl.tradeengine.backtest.scouts;

import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Exit;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Recovery;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Trigger;
import pl.tradeengine.backtest.scouts.ScoutsBacktest.Strategy;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Candle;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Model;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Settings;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.SizePolicy;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Steps 3–4 of {@code docs/zwiadowcy-sekwencyjnosc.md} on the H1 bias (buy H1&gt;M10&gt;M5 −50/−50 without spacing,
 * exit at the sell alert H1&gt;M10&gt;M5 +60/+70), both position models, stop 1–5%: every {@link ScoutPolicy}
 * (trigger × losses to trigger × scout size 0.1/0.01/0 × exit × recovery = 48) against three references.
 *
 * <ol>
 *   <li>always full size;</li>
 *   <li>a constant size equal to the scouts' mean multiplier — the same average exposure;</li>
 *   <li>the scouts' own sizes shifted in time: every circular shift of the multiplier sequence over the trades, so the
 *       reduced stretches keep their number and lengths but fall at random places.</li>
 * </ol>
 * A scout of size 0 still takes the trade (virtually), so every variant trades exactly the same entries and exits;
 * only the sizes differ. That is what makes 2 and 3 exact. Writes {@code output/scouts_filter_h1.csv}.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.scouts.ScoutsFilterBacktest</pre>
 */
public class ScoutsFilterBacktest {

    record Outcome(double compoundPct, double maxDdPct) {
        double ratio() {
            return maxDdPct == 0 ? Double.NaN : compoundPct / maxDdPct;
        }
    }

    record Row(Model model, double sl, ScoutPolicy policy, int trades, Outcome base, Outcome scouts, double meanMultiplier,
               Outcome constant, double shiftP, double shiftRatioP, double scoutSharePct, int periods, double meanPeriod,
               double savedPct, double missedPct, int yearsBetter, int years) {}

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Candle> candles = ScoutsBacktest.candles(m5);
        Strategy h1 = ScoutsBacktest.strategies(m5).get(2);
        List<ScoutPolicy> policies = policies();

        List<Row> rows = new ArrayList<>();
        for (Model model : Model.values()) {
            for (double sl = 1; sl <= 5.001; sl += 0.5) {
                Settings set = new Settings(model, Double.NaN, sl, ScoutsBacktest.FEE, model == Model.ONE_AT_A_TIME ? 1 : 0.25,
                        model == Model.ONE_AT_A_TIME ? 1 : 4);
                List<Trade> base = new SignalTradeSimulator(set, SizePolicy.FULL).run(candles, h1.buys(), h1.sells());
                for (ScoutPolicy p : policies) {
                    List<Trade> t = new SignalTradeSimulator(set, p).run(candles, h1.buys(), h1.sells());
                    rows.add(row(model, sl, p, base, t, set.size()));
                }
            }
            System.out.printf("%s policzone%n", model);
        }
        write(rows);
        report(rows);
    }

    static List<ScoutPolicy> policies() {
        List<ScoutPolicy> out = new ArrayList<>();
        for (Trigger tr : Trigger.values()) {
            for (int k : new int[]{1, 2}) {
                for (double s : new double[]{0.1, 0.01, 0}) {
                    for (Exit e : Exit.values()) {
                        for (Recovery r : Recovery.values()) {
                            out.add(new ScoutPolicy(tr, k, s, e, r));
                        }
                    }
                }
            }
        }
        return out;
    }

    static Row row(Model model, double sl, ScoutPolicy p, List<Trade> base, List<Trade> scouts, double size) {
        if (base.size() != scouts.size()) {
            throw new IllegalStateException("the scouts changed the trades: " + base.size() + " vs " + scouts.size());
        }
        int n = base.size();
        double[] m = new double[n];
        for (int i = 0; i < n; i++) {
            if (base.get(i).entryMs() != scouts.get(i).entryMs() || base.get(i).exitMs() != scouts.get(i).exitMs()) {
                throw new IllegalStateException("the scouts changed trade " + i);
            }
            m[i] = scouts.get(i).size() / size;
        }
        double[] ones = new double[n];
        java.util.Arrays.fill(ones, 1);
        double mean = java.util.Arrays.stream(m).average().orElse(1);
        double[] constant = new double[n];
        java.util.Arrays.fill(constant, mean);
        Outcome b = outcome(base, ones);
        Outcome s = outcome(base, m);
        Outcome c = outcome(base, constant);

        int hits = 0;
        int ratioHits = 0;
        double[] shifted = new double[n];
        for (int k = 1; k < n; k++) {
            for (int i = 0; i < n; i++) {
                shifted[i] = m[(i + k) % n];
            }
            Outcome o = outcome(base, shifted);
            if (o.compoundPct() >= s.compoundPct()) {
                hits++;
            }
            if (o.ratio() >= s.ratio()) {
                ratioHits++;
            }
        }
        int scoutTrades = 0;
        int periods = 0;
        double saved = 0;
        double missed = 0;
        for (int i = 0; i < n; i++) {
            if (m[i] < 1) {
                scoutTrades++;
                if (i == 0 || m[i - 1] >= 1) {
                    periods++;
                }
                double cut = (1 - m[i]) * base.get(i).equityPct();
                if (cut < 0) {
                    saved -= cut;
                } else {
                    missed += cut;
                }
            }
        }
        Map<Integer, double[]> years = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            int y = Instant.ofEpochMilli(base.get(i).exitMs()).atZone(ZoneOffset.UTC).getYear();
            double[] v = years.computeIfAbsent(y, k -> new double[2]);
            v[0] += m[i] * base.get(i).equityPct();
            v[1] += mean * base.get(i).equityPct();
        }
        int better = (int) years.values().stream().filter(v -> v[0] > v[1]).count();
        return new Row(model, sl, p, n, b, s, mean, c, (hits + 1.0) / n, (ratioHits + 1.0) / n,
                100.0 * scoutTrades / Math.max(1, n), periods, periods == 0 ? 0 : (double) scoutTrades / periods, saved, missed,
                better, years.size());
    }

    /** Compounded over the trades in exit order, each trade's result times its multiplier. */
    static Outcome outcome(List<Trade> trades, double[] multiplier) {
        Integer[] order = new Integer[trades.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, Comparator.comparingLong(i -> trades.get(i).exitMs()));
        double eq = 1;
        double peak = 1;
        double dd = 0;
        for (int i : order) {
            eq *= 1 + multiplier[i] * trades.get(i).equityPct() / 100;
            peak = Math.max(peak, eq);
            dd = Math.max(dd, 1 - eq / peak);
        }
        return new Outcome((eq - 1) * 100, dd * 100);
    }

    static void report(List<Row> rows) {
        for (Model model : Model.values()) {
            List<Row> fam = rows.stream().filter(r -> r.model() == model).toList();
            System.out.printf("%n══ bias H1, wyjście na alercie · %s ══%n", model == Model.ONE_AT_A_TIME ? "jedna pozycja naraz (x1)" : "każdy alert (¼, maks. 4)");
            System.out.println("bez zwiadowców:");
            fam.stream().filter(r -> r.policy().equals(policies().getFirst())).forEach(r -> System.out.printf(Locale.ROOT,
                    "  SL %.1f%%: %d transakcji, wynik %+.1f%%, maks. DD %.1f%%, wynik/DD %.2f%n", r.sl(), r.trades(),
                    r.base().compoundPct(), r.base().maxDdPct(), r.base().ratio()));
            System.out.println("zwiadowcy                       SL   | wynik  (bez | stała tej ekspozycji) | maks. DD (bez | stała) | wynik/DD (bez | stała) | p przesunięć: wynik, wynik/DD | w trybie zwiadowców | okresy (śr. dł.) | oszczędzone / utracone | lata lepsze od stałej");
            ScoutPolicy his = new ScoutPolicy(Trigger.FULL_SL, 1, 0.1, Exit.NET_GE_ZERO, Recovery.IMMEDIATE);
            ScoutPolicy ea = new ScoutPolicy(Trigger.ANY_LOSS, 1, 0.01, Exit.NET_GE_ZERO, Recovery.IMMEDIATE);
            System.out.println("— jego reguła ze strony (pełny SL, x0,1, pierwszy wynik ≥ 0, od razu x1):");
            fam.stream().filter(r -> r.policy().equals(his)).forEach(ScoutsFilterBacktest::print);
            System.out.println("— reguła z jego EA (każda strata, x0,01, wynik ≥ 0, od razu x1):");
            fam.stream().filter(r -> r.policy().equals(ea)).forEach(ScoutsFilterBacktest::print);
            System.out.println("— 10 najlepszych po wyniku/DD (spośród " + fam.size() + "):");
            fam.stream().sorted(Comparator.comparingDouble((Row r) -> r.scouts().ratio()).reversed()).limit(10).forEach(ScoutsFilterBacktest::print);
            long beatBase = fam.stream().filter(r -> r.scouts().compoundPct() > r.base().compoundPct()).count();
            long beatConst = fam.stream().filter(r -> r.scouts().compoundPct() > r.constant().compoundPct()).count();
            long beatConstRatio = fam.stream().filter(r -> r.scouts().ratio() > r.constant().ratio()).count();
            long sig = fam.stream().filter(r -> r.shiftP() < 0.05).count();
            long sigRatio = fam.stream().filter(r -> r.shiftRatioP() < 0.05).count();
            long beatBaseRatio = fam.stream().filter(r -> r.scouts().ratio() > r.base().ratio()).count();
            System.out.printf(Locale.ROOT, "z %d wariantów: wynik lepszy niż bez zwiadowców %d, lepszy niż stała tej ekspozycji %d; wynik/DD lepszy niż bez %d, niż stała %d; "
                            + "przesunięcia p<0,05: wynik %d, wynik/DD %d%n", fam.size(), beatBase, beatConst, beatBaseRatio, beatConstRatio, sig, sigRatio);
        }
    }

    static void print(Row r) {
        System.out.printf(Locale.ROOT, "%-30s %.1f%% | %+6.1f%% (%+6.1f | %+6.1f)       | %5.1f%% (%5.1f | %5.1f) | %5.2f (%5.2f | %5.2f)  | %.3f, %.3f                  | %5.1f%%              | %3d (%4.1f)        | %6.1f / %6.1f        | %d z %d%n",
                r.policy().label(), r.sl(), r.scouts().compoundPct(), r.base().compoundPct(), r.constant().compoundPct(),
                r.scouts().maxDdPct(), r.base().maxDdPct(), r.constant().maxDdPct(), r.scouts().ratio(), r.base().ratio(),
                r.constant().ratio(), r.shiftP(), r.shiftRatioP(), r.scoutSharePct(), r.periods(), r.meanPeriod(), r.savedPct(),
                r.missedPct(), r.yearsBetter(), r.years());
    }

    static void write(List<Row> rows) throws Exception {
        StringBuilder csv = new StringBuilder("model,sl,trigger,losses,scout_size,exit,recovery,trades,base_pct,base_dd,scouts_pct,scouts_dd,"
                + "mean_multiplier,constant_pct,constant_dd,shift_p,shift_ratio_p,scout_share_pct,periods,mean_period,saved_pct,missed_pct,years_better,years\n");
        for (Row r : rows) {
            ScoutPolicy p = r.policy();
            csv.append(String.format(Locale.ROOT, "%s,%.1f,%s,%d,%s,%s,%s,%d,%.2f,%.2f,%.2f,%.2f,%.4f,%.2f,%.2f,%.4f,%.4f,%.1f,%d,%.2f,%.2f,%.2f,%d,%d%n",
                    r.model(), r.sl(), p.trigger(), p.lossesToTrigger(), p.scoutSize(), p.exit(), p.recovery(), r.trades(),
                    r.base().compoundPct(), r.base().maxDdPct(), r.scouts().compoundPct(), r.scouts().maxDdPct(), r.meanMultiplier(),
                    r.constant().compoundPct(), r.constant().maxDdPct(), r.shiftP(), r.shiftRatioP(), r.scoutSharePct(), r.periods(),
                    r.meanPeriod(), r.savedPct(), r.missedPct(), r.yearsBetter(), r.years()));
        }
        Path out = Path.of("output/scouts_filter_h1.csv");
        Files.writeString(out, csv);
        System.out.println("zapisano " + out);
    }
}
