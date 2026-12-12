package pl.tradeengine.backtest.scouts;

import pl.tradeengine.backtest.AccumulationTimeframeGridBacktest;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.backtest.scouts.LossClustering.Result;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Alert;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Candle;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Model;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Reason;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Settings;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.SizePolicy;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Steps 1–2 of {@code docs/zwiadowcy-sekwencyjnosc.md} on our three strategies: their alerts as long trades (no
 * scouts yet), then whether the losses come in runs — the condition for the scouts to help at all.
 *
 * <ul>
 *   <li>dry run: buy H4&gt;M15&gt;M5 −60/−50, sell D1&gt;M15&gt;M5 +40/+40;</li>
 *   <li>swing: buy H8&gt;M10&gt;M5 −50/−50, sell H12&gt;M10&gt;M5 +50/+40;</li>
 *   <li>H1 bias: buy H1&gt;M10&gt;M5 −50/−50 without spacing, sell H1&gt;M10&gt;M5 +60/+70 (3.24).</li>
 * </ul>
 * Two position models (one at a time at x1; each alert ¼, at most 4 open), two exits (the next sell alert; a take
 * profit 1–4% in steps of 0.5), stop 1–5% in steps of 0.5, fee 0.045% per side, long only, x1. CRYPTO:BTCUSD M5,
 * 2022-07 → 2026-11. Writes {@code output/scouts_trades_grid.csv}.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.scouts.ScoutsBacktest</pre>
 */
public class ScoutsBacktest {

    static final Instant FROM = Instant.parse("2022-07-01T00:00:00Z");
    static final Instant TO = Instant.parse("2026-12-01T00:00:00Z");
    static final double FEE = 0.045;
    static final int PERMUTATIONS = 1000;

    public record Strategy(String name, List<Alert> buys, List<Alert> sells) {}

    record Row(String strategy, Model model, double tp, double sl, List<Trade> trades, Stats stats, Result byTrade,
               Result byCycle) {}

    record Stats(int trades, double perMonth, double winPct, double avgNetPct, double sumPct, double compoundPct,
                 double maxDdPct, double avgMonthPct, double positiveMonthsPct, int ambiguous, int ended) {}

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Candle> candles = candles(m5);
        List<Strategy> strategies = strategies(m5);
        double hold = (candles.getLast().close() / candles.getFirst().open() - 1) * 100;
        int months = (int) YearMonth.from(FROM.atZone(ZoneOffset.UTC)).until(YearMonth.from(TO.atZone(ZoneOffset.UTC)), java.time.temporal.ChronoUnit.MONTHS);
        System.out.printf(Locale.ROOT, "BTC %s → %s: %.0f → %.0f (hold %+.1f%%), %d mies.%n", FROM, TO,
                candles.getFirst().open(), candles.getLast().close(), hold, months);

        List<Row> rows = new ArrayList<>();
        for (Strategy s : strategies) {
            System.out.printf("%s: %d zakupów, %d sprzedaży%n", s.name(), s.buys().size(), s.sells().size());
            for (Model model : Model.values()) {
                for (double tp : tps()) {
                    for (double sl = 1; sl <= 5.001; sl += 0.5) {
                        Settings set = new Settings(model, tp, sl, FEE, model == Model.ONE_AT_A_TIME ? 1 : 0.25,
                                model == Model.ONE_AT_A_TIME ? 1 : 4);
                        List<Trade> t = new SignalTradeSimulator(set, SizePolicy.FULL).run(candles, s.buys(), s.sells());
                        rows.add(new Row(s.name(), model, tp, sl, t, stats(t, months),
                                LossClustering.of(LossClustering.trades(t), PERMUTATIONS, 20261213L),
                                LossClustering.of(LossClustering.cycles(t), PERMUTATIONS, 20261213L)));
                    }
                }
            }
        }
        write(rows);
        report(rows, strategies);
    }

    static double[] tps() {
        double[] t = new double[8];
        t[0] = Double.NaN;
        for (int i = 1; i < 8; i++) {
            t[i] = 0.5 + 0.5 * i;
        }
        return t;
    }

    static void report(List<Row> rows, List<Strategy> strategies) {
        for (Strategy s : strategies) {
            for (Model model : Model.values()) {
                System.out.printf("%n══ %s · %s ══%n", s.name(), model == Model.ONE_AT_A_TIME ? "jedna pozycja naraz (x1)" : "każdy alert (¼, maks. 4)");
                System.out.println("wyjście   SL  | transakcje/mies. | zyskowne | śr. netto | wynik (proc. skł.) | maks. DD | śr. mies. | mies. na plusie | P(S|S) P(S|Z) p     | cykle: P(S|S) P(S|Z) p");
                List<Row> fam = rows.stream().filter(r -> r.strategy().equals(s.name()) && r.model() == model).toList();
                for (boolean signal : new boolean[]{true, false}) {
                    fam.stream().filter(r -> Double.isNaN(r.tp()) == signal)
                            .sorted(Comparator.comparingDouble((Row r) -> r.stats().compoundPct()).reversed()).limit(signal ? 3 : 5)
                            .forEach(ScoutsBacktest::printRow);
                }
                long sigTrades = fam.stream().filter(r -> r.byTrade().diffP() < 0.05).count();
                long sigCycles = fam.stream().filter(r -> r.byCycle().diffP() < 0.05).count();
                double medDiff = median(fam.stream().mapToDouble(r -> r.byTrade().diff()).filter(x -> !Double.isNaN(x)).toArray());
                double medDiffC = median(fam.stream().mapToDouble(r -> r.byCycle().diff()).filter(x -> !Double.isNaN(x)).toArray());
                double medZ = median(fam.stream().mapToDouble(r -> r.byTrade().runsZ()).filter(x -> !Double.isNaN(x)).toArray());
                System.out.printf(Locale.ROOT, "grupowanie strat w %d ustawieniach: transakcje p<0,05 w %d (mediana P(S|S)−P(S|Z) %+.3f, runs z %+.2f); cykle p<0,05 w %d (mediana %+.3f)%n",
                        fam.size(), sigTrades, medDiff, medZ, sigCycles, medDiffC);
            }
        }
    }

    static void printRow(Row r) {
        Stats s = r.stats();
        String exit = Double.isNaN(r.tp()) ? "sygnał " : String.format(Locale.ROOT, "TP %.1f%%", r.tp());
        System.out.printf(Locale.ROOT, "%-8s %.1f%% | %5d (%5.1f)    | %5.1f%%   | %+6.3f%%  | %+8.1f%%          | %5.1f%%   | %+5.2f%%   | %4.0f%%            | %.2f  %.2f  %.3f | %.2f  %.2f  %.3f%n",
                exit, r.sl(), s.trades(), s.perMonth(), s.winPct(), s.avgNetPct(), s.compoundPct(), s.maxDdPct(), s.avgMonthPct(),
                s.positiveMonthsPct(), r.byTrade().pLossAfterLoss(), r.byTrade().pLossAfterWin(), r.byTrade().diffP(),
                r.byCycle().pLossAfterLoss(), r.byCycle().pLossAfterWin(), r.byCycle().diffP());
    }

    public static Stats stats(List<Trade> trades, int months) {
        int n = trades.size();
        double wins = trades.stream().filter(t -> t.netPct() > 0).count();
        double avg = trades.stream().mapToDouble(Trade::netPct).average().orElse(Double.NaN);
        double sum = trades.stream().mapToDouble(Trade::equityPct).sum();
        List<Trade> byExit = trades.stream().sorted(Comparator.comparingLong(Trade::exitMs)).toList();
        double eq = 1;
        double peak = 1;
        double dd = 0;
        Map<YearMonth, Double> monthly = new TreeMap<>();
        for (YearMonth ym = YearMonth.from(FROM.atZone(ZoneOffset.UTC)); ym.isBefore(YearMonth.from(TO.atZone(ZoneOffset.UTC))); ym = ym.plusMonths(1)) {
            monthly.put(ym, 0.0);
        }
        for (Trade t : byExit) {
            eq *= 1 + t.equityPct() / 100;
            peak = Math.max(peak, eq);
            dd = Math.max(dd, 1 - eq / peak);
            monthly.merge(YearMonth.from(Instant.ofEpochMilli(t.exitMs()).atZone(ZoneOffset.UTC)), t.equityPct(), Double::sum);
        }
        double avgMonth = monthly.values().stream().mapToDouble(x -> x).average().orElse(0);
        double positive = 100.0 * monthly.values().stream().filter(x -> x > 0).count() / monthly.size();
        int ambiguous = (int) trades.stream().filter(Trade::ambiguous).count();
        int ended = (int) trades.stream().filter(t -> t.reason() == Reason.END).count();
        return new Stats(n, (double) n / months, n == 0 ? Double.NaN : 100 * wins / n, avg, sum, (eq - 1) * 100, dd * 100,
                avgMonth, positive, ambiguous, ended);
    }

    static void write(List<Row> rows) throws Exception {
        StringBuilder csv = new StringBuilder("strategy,model,exit,tp,sl,trades,per_month,win_pct,avg_net_pct,sum_pct,compound_pct,max_dd_pct,"
                + "avg_month_pct,positive_months_pct,ambiguous,ended,p_loss,p_loss_after_loss,p_loss_after_win,after_loss,after_win,diff_p,"
                + "runs_z,mean_loss_streak,streak_p,cycles,cycle_p_loss,cycle_p_ll,cycle_p_lw,cycle_diff_p,cycle_runs_z\n");
        for (Row r : rows) {
            Stats s = r.stats();
            Result t = r.byTrade();
            Result c = r.byCycle();
            csv.append(String.format(Locale.ROOT, "%s,%s,%s,%.1f,%.1f,%d,%.2f,%.2f,%.4f,%.2f,%.2f,%.2f,%.3f,%.1f,%d,%d,%.4f,%.4f,%.4f,%d,%d,%.4f,%.3f,%.3f,%.4f,%d,%.4f,%.4f,%.4f,%.4f,%.3f%n",
                    r.strategy(), r.model(), Double.isNaN(r.tp()) ? "signal" : "tp", Double.isNaN(r.tp()) ? 0 : r.tp(), r.sl(),
                    s.trades(), s.perMonth(), s.winPct(), s.avgNetPct(), s.sumPct(), s.compoundPct(), s.maxDdPct(), s.avgMonthPct(),
                    s.positiveMonthsPct(), s.ambiguous(), s.ended(), t.pLoss(), t.pLossAfterLoss(), t.pLossAfterWin(), t.afterLoss(),
                    t.afterWin(), t.diffP(), t.runsZ(), t.meanLossStreak(), t.streakP(), c.n(), c.pLoss(), c.pLossAfterLoss(),
                    c.pLossAfterWin(), c.diffP(), c.runsZ()));
        }
        Path out = Path.of("output/scouts_trades_grid.csv");
        Files.writeString(out, csv);
        System.out.println("zapisano " + out);
    }

    public static List<Candle> candles(List<PriceCandle> m5) {
        return m5.stream().filter(k -> !k.openTime().toInstant().isBefore(FROM) && k.openTime().toInstant().isBefore(TO))
                .map(k -> new Candle(k.openTime().toInstant().toEpochMilli(), k.closeTime().toInstant().toEpochMilli(),
                        k.open().doubleValue(), k.high().doubleValue(), k.low().doubleValue(), k.close().doubleValue())).toList();
    }

    public static List<Strategy> strategies(List<PriceCandle> m5) {
        Map<String, List<Bar>> tf = new TreeMap<>();
        for (var e : Map.of("M5", 5, "M10", 10, "M15", 15, "H1", 60, "H4", 240, "H8", 480, "H12", 720, "D1", 1440).entrySet()) {
            tf.put(e.getKey(), AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(e.getValue())));
        }
        return List.of(
                strategy("na sucho H4/D1>M15>M5", tf, "H4", "M15", new Config(-60, -50, 1, 3), "D1", "M15", new Config(-40, -40, 1, 3)),
                strategy("swing H8/H12>M10>M5", tf, "H8", "M10", new Config(-50, -50, 1, 3), "H12", "M10", new Config(-50, -40, 1, 3)),
                strategy("bias H1>M10>M5", tf, "H1", "M10", new Config(-50, -50, 0, 3), "H1", "M10", new Config(-60, -70, 1, 3)));
    }

    static Strategy strategy(String name, Map<String, List<Bar>> tf, String buyContext, String buyWindow, Config buy,
                             String sellContext, String sellWindow, Config sell) {
        var bought = new MomentumAccumulationSimulator(buy).run(tf.get("M5"), tf.get(buyWindow), tf.get(buyContext));
        var sold = SignalMirror.result(new MomentumAccumulationSimulator(sell).run(SignalMirror.bars(tf.get("M5")),
                SignalMirror.bars(tf.get(sellWindow)), SignalMirror.bars(tf.get(sellContext))));
        return new Strategy(name, alerts(bought.buys(), true), alerts(sold.buys(), false));
    }

    static List<Alert> alerts(List<MomentumAccumulationSimulator.Buy> list, boolean buy) {
        return list.stream().filter(b -> !b.time().toInstant().isBefore(FROM) && b.time().toInstant().isBefore(TO))
                .map(b -> new Alert(b.time().toInstant().toEpochMilli(), b.price(), buy ? b.cycle() : -1)).toList();
    }

    static double median(double[] x) {
        if (x.length == 0) {
            return Double.NaN;
        }
        double[] s = x.clone();
        java.util.Arrays.sort(s);
        return s[s.length / 2];
    }
}
