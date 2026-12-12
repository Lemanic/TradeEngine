package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.AccumulationGridBacktest.GridData;
import pl.tradeengine.backtest.AccumulationGridBacktest.PeriodDef;
import pl.tradeengine.backtest.AccumulationGridBacktest.Row;
import pl.tradeengine.backtest.AccumulationGridBacktest.Variant;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CompoundingSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
import pl.tradeengine.backtest.accumulation.ProfitTakingSimulator;
import pl.tradeengine.backtest.accumulation.ProfitTakingSimulator.Outcome;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Track;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The accumulation winner (the buying grid's first finalist on the same periods) with profit-taking on top, against the same accumulation
 * that never sells. Candidates for the selling side: the finalists of the selling grid
 * ({@code AccumulationGridBacktest ... sell}), the mirror image of the buying rule, and the best variant
 * with an H4 context — each at several sizes of a sale ({@link #SELL_FRACTIONS} of the BTC held). Proceeds
 * are reinvested by the following buys, a share of the pot per buy ({@value #DEFAULT_REINVEST_SHARE} unless given).
 *
 * <p>The pair is chosen on the in-sample period only (equity against holding); out-of-sample is reported
 * for every row but chooses nothing. Writes {@code output/<name>_profit_taking.csv} and a Pine script with
 * both the buys and the sales of the chosen pair.
 *
 * <p>Usage: {@code ProfitTakingBacktest [asset|csvPath] [reinvestShare]}.
 */
@Slf4j
public class ProfitTakingBacktest {

    static final double[] SELL_FRACTIONS = {0.10, 0.25, 0.50};
    static final double DEFAULT_REINVEST_SHARE = 0.25;
    static double reinvestShare = DEFAULT_REINVEST_SHARE;

    record Candidate(String role, Row row) {}

    record Line(Candidate candidate, double fraction, Map<String, Outcome> outcomes) {
        Outcome is() {
            return outcomes.get(AccumulationGridBacktest.selection().name());
        }
    }

    public static void main(String[] args) throws Exception {
        GridData data = AccumulationGridBacktest.load(args.length > 0 ? args[0] : "btc");
        reinvestShare = args.length > 1 ? Double.parseDouble(args[1]) : DEFAULT_REINVEST_SHARE;
        String name = data.name();
        String suffix = (reinvestShare == DEFAULT_REINVEST_SHARE ? "" : String.format(Locale.ROOT, "_reinvest%.0f", reinvestShare * 100))
                + AccumulationGridBacktest.periodsSuffix();

        // The buying side is the winner of the buying grid on the same periods.
        Row buyRow = AccumulationGridBacktest.finalists(AccumulationGridBacktest.run(data, Side.BUY)).getFirst();
        Variant buyVariant = buyRow.variant;
        Result buys = buyRow.result;
        List<Signal> buySignals = buys.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();

        List<Row> sellRows = AccumulationGridBacktest.run(data, Side.SELL);
        List<Candidate> candidates = new ArrayList<>();
        List<Row> finalists = AccumulationGridBacktest.finalists(sellRows);
        for (int i = 0; i < finalists.size(); i++) {
            candidates.add(new Candidate("siatka #" + (i + 1), finalists.get(i)));
        }
        Row mirror = AccumulationGridBacktest.reference(sellRows, Side.SELL);
        candidates.add(new Candidate("lustro zakupów", mirror));
        AccumulationGridBacktest.ranked(sellRows).stream()
                .filter(r -> r.variant.context() == Timeframe.H4 && !r.spike && r != mirror).findFirst()
                .ifPresent(r -> candidates.add(new Candidate("najlepszy z H4", r)));

        List<PeriodDef> periods = new ArrayList<>(AccumulationGridBacktest.PERIODS);
        if (periods.size() > 1) {
            periods.add(new PeriodDef("CAŁOŚĆ", periods.getFirst().from(), periods.getLast().toExclusive()));
        }
        List<Line> lines = new ArrayList<>();
        for (Candidate c : candidates) {
            List<Signal> sells = c.row().real().buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
            for (double f : SELL_FRACTIONS) {
                ProfitTakingSimulator sim = new ProfitTakingSimulator(new ProfitTakingSimulator.Settings(
                        AccumulationGridBacktest.BUDGET.monthlyBudget(), AccumulationGridBacktest.BUDGET.packetsPerMonth(),
                        AccumulationGridBacktest.BUDGET.sweepAfter(), f, reinvestShare, 0), data.scorerCandles(Timeframe.D1));
                Map<String, Outcome> outcomes = new LinkedHashMap<>();
                for (PeriodDef p : periods) {
                    outcomes.put(p.name(), sim.run(buySignals, sells, p.from(), p.toExclusive()));
                }
                lines.add(new Line(c, f, outcomes));
            }
        }
        lines.sort(Comparator.comparingDouble((Line l) -> l.is().vsHoldPct()).reversed());
        Line best = lines.getFirst();

        report(name, buyVariant, lines, periods, buys.buys().size());
        writeCsv(Paths.get("output/" + name + "_profit_taking" + suffix + ".csv"), lines, periods);
        exportPine(name + suffix, buyVariant, buys, best, periods);
        compounding(name, buyVariant, data, buySignals, candidates, periods);
        runnerStudy(name + suffix, buyVariant, data, buys, candidates, periods);
    }

    static final double[] CORE_FRACTIONS = {0, 0.30, 0.50, 0.70};
    static final double[] LADDER = {0.10, 0.25, 0.50};

    /** One row of the runner study: the best sale for a core (and, compounding, a buy sizing), chosen on the ranking period. */
    record RunnerPick(String mode, String sizing, double core, Candidate candidate, double sellFraction,
                      Map<String, double[]> byPeriod) {}

    /**
     * The runner: a core of {@link #CORE_FRACTIONS} of all BTC bought is never sold, profit is taken only above
     * it. For each core the best candidate and sale size is picked on the ranking period, in both money models;
     * compounding also with the {@link #LADDER} sizing of a cycle's buys (10% of cash, then 25%, then 50%, no
     * fourth buy). {@code byPeriod} holds: monthly — vs holding %, BTC-equivalent vs holding %; compounding —
     * return %, max drawdown %, buying-only return %, buy-and-hold return %.
     */
    private static void runnerStudy(String name, Variant buyVariant, GridData data, Result buys, List<Candidate> candidates,
                                    List<PeriodDef> periods) throws java.io.IOException {
        List<Signal> buySignals = buys.buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
        List<CompoundingSimulator.NumberedSignal> numbered = buys.buys().stream()
                .map(b -> new CompoundingSimulator.NumberedSignal(new Signal(b.time().toInstant(), b.price()), b.number())).toList();
        String rank = AccumulationGridBacktest.selection().name();
        List<RunnerPick> picks = new ArrayList<>();
        List<String> csv = new ArrayList<>();
        csv.add("mode,sizing,core,candidate,sell_variant,sell_fraction,period,a,b,c,d");

        for (double core : CORE_FRACTIONS) {
            RunnerPick best = null;
            for (Candidate c : candidates) {
                List<Signal> sells = sells(c);
                for (double f : SELL_FRACTIONS) {
                    ProfitTakingSimulator sim = new ProfitTakingSimulator(new ProfitTakingSimulator.Settings(
                            AccumulationGridBacktest.BUDGET.monthlyBudget(), AccumulationGridBacktest.BUDGET.packetsPerMonth(),
                            AccumulationGridBacktest.BUDGET.sweepAfter(), f, reinvestShare, core), data.scorerCandles(Timeframe.D1));
                    Map<String, double[]> by = new LinkedHashMap<>();
                    for (PeriodDef p : periods) {
                        Outcome o = sim.run(buySignals, sells, p.from(), p.toExclusive());
                        by.put(p.name(), new double[]{o.vsHoldPct(), o.btcEquivalentVsHoldPct(), o.btc(), o.holdBtc()});
                    }
                    RunnerPick pick = new RunnerPick("wpłaty", "pakiet 1/4", core, c, f, by);
                    csvRows(csv, pick);
                    if (best == null || by.get(rank)[0] > best.byPeriod().get(rank)[0]) {
                        best = pick;
                    }
                }
            }
            picks.add(best);
        }

        for (String sizing : List.of("25% gotówki", "drabinka 10/25/50")) {
            double[] ladder = sizing.startsWith("drabinka") ? LADDER : null;
            for (double core : CORE_FRACTIONS) {
                RunnerPick best = null;
                for (Candidate c : candidates) {
                    List<Signal> sells = sells(c);
                    for (double f : SELL_FRACTIONS) {
                        CompoundingSimulator sim = new CompoundingSimulator(new CompoundingSimulator.Settings(
                                COMPOUND_CAPITAL, 0.25, f, core, ladder), data.scorerCandles(Timeframe.D1));
                        Map<String, double[]> by = new LinkedHashMap<>();
                        for (PeriodDef p : periods) {
                            CompoundingSimulator.Outcome o = sim.runNumbered(numbered, sells, p.from(), p.toExclusive());
                            by.put(p.name(), new double[]{o.trading().returnPct(COMPOUND_CAPITAL), o.trading().maxDrawdownPct(),
                                    o.buyingOnly().returnPct(COMPOUND_CAPITAL), o.buyAndHold().returnPct(COMPOUND_CAPITAL)});
                        }
                        RunnerPick pick = new RunnerPick("składany", sizing, core, c, f, by);
                        csvRows(csv, pick);
                        if (best == null || by.get(rank)[0] > best.byPeriod().get(rank)[0]) {
                            best = pick;
                        }
                    }
                }
                picks.add(best);
            }
        }

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ RUNNER · %s · zakupy %s · najlepsza sprzedaż dla każdego rdzenia (wybór na %s) ══%n",
                name.toUpperCase(Locale.ROOT), buyVariant.label(), rank));
        s.append("WPŁATY 1000 USD/mies. — portfel i BTC wobec samej akumulacji\n");
        s.append(String.format(Locale.ROOT, "%-6s %-24s %5s", "rdzeń", "sprzedaż", "część"));
        periods.forEach(p -> s.append(String.format(Locale.ROOT, " | %-7s %8s %8s", p.name(), "portfel", "BTC")));
        s.append('\n');
        for (RunnerPick p : picks) {
            if (!p.mode().equals("wpłaty")) {
                continue;
            }
            s.append(String.format(Locale.ROOT, "%5.0f%% %-24s %4.0f%%", p.core() * 100, p.candidate().row().variant.label(),
                    p.sellFraction() * 100));
            periods.forEach(per -> s.append(String.format(Locale.ROOT, " | %-7s %+7.2f%% %+7.2f%%", "",
                    p.byPeriod().get(per.name())[0], p.byPeriod().get(per.name())[1])));
            s.append('\n');
        }
        s.append(String.format(Locale.ROOT, "%nPROCENT SKŁADANY od %.0f USD — wynik i najgłębsze obsunięcie (tylko zakupy / trzymaj w nawiasie)%n",
                COMPOUND_CAPITAL));
        s.append(String.format(Locale.ROOT, "%-18s %-6s %-24s %5s", "zakupy", "rdzeń", "sprzedaż", "część"));
        periods.forEach(p -> s.append(String.format(Locale.ROOT, " | %-7s %8s %7s %18s", p.name(), "wynik", "maxDD", "(zakupy / trzymaj)")));
        s.append('\n');
        for (RunnerPick p : picks) {
            if (!p.mode().equals("składany")) {
                continue;
            }
            s.append(String.format(Locale.ROOT, "%-18s %5.0f%% %-24s %4.0f%%", p.sizing(), p.core() * 100,
                    p.candidate().row().variant.label(), p.sellFraction() * 100));
            periods.forEach(per -> {
                double[] v = p.byPeriod().get(per.name());
                s.append(String.format(Locale.ROOT, " | %-7s %+7.1f%% %+6.1f%% (%+6.0f%% / %+6.0f%%)", "", v[0], v[1], v[2], v[3]));
            });
            s.append('\n');
        }
        log.info(s.toString());
        Path out = Paths.get("output/" + name + "_runner.csv");
        Files.write(out, csv);
        log.info("Runner study written to {}", out);
    }

    private static List<Signal> sells(Candidate c) {
        return c.row().real().buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
    }

    private static void csvRows(List<String> csv, RunnerPick p) {
        p.byPeriod().forEach((period, v) -> csv.add(String.format(Locale.ROOT, "%s,%s,%.2f,%s,%s,%.2f,%s,%.4f,%.4f,%.6f,%.6f",
                p.mode(), p.sizing(), p.core(), p.candidate().role(), p.candidate().row().variant.label(), p.sellFraction(),
                period, v[0], v[1], v[2], v[3])));
    }

    static final double COMPOUND_CAPITAL = 1000;
    static final double[] COMPOUND_BUY_FRACTIONS = {0.10, 0.25};
    static final double[] COMPOUND_SELL_FRACTIONS = {0, 0.10, 0.25, 0.50};

    record CompoundLine(Candidate candidate, double buyFraction, double sellFraction,
                        Map<String, CompoundingSimulator.Outcome> outcomes) {
        CompoundingSimulator.Outcome is() {
            return outcomes.get(AccumulationGridBacktest.selection().name());
        }
    }

    /**
     * Percent sizing that compounds: one pot of {@value #COMPOUND_CAPITAL} USD, no deposits; every buy spends a
     * share of the cash in hand, every sale sells a share of the BTC. Chosen on IS by the end value of the pot.
     * A sell fraction of 0 is buying only, so it appears once, not per candidate.
     */
    private static void compounding(String name, Variant buyVariant, GridData data, List<Signal> buySignals, List<Candidate> candidates,
                                    List<PeriodDef> periods) throws java.io.IOException {
        List<CompoundLine> lines = new ArrayList<>();
        for (double bf : COMPOUND_BUY_FRACTIONS) {
            for (double sf : COMPOUND_SELL_FRACTIONS) {
                for (Candidate c : sf == 0 ? candidates.subList(0, 1) : candidates) {
                    List<Signal> sells = c.row().real().buys().stream()
                            .map(b -> new Signal(b.time().toInstant(), b.price())).toList();
                    CompoundingSimulator sim = new CompoundingSimulator(
                            new CompoundingSimulator.Settings(COMPOUND_CAPITAL, bf, sf), data.scorerCandles(Timeframe.D1));
                    Map<String, CompoundingSimulator.Outcome> outcomes = new LinkedHashMap<>();
                    for (PeriodDef p : periods) {
                        outcomes.put(p.name(), sim.run(buySignals, sf == 0 ? List.of() : sells, p.from(), p.toExclusive()));
                    }
                    lines.add(new CompoundLine(sf == 0 ? new Candidate("tylko zakupy", c.row()) : c, bf, sf, outcomes));
                }
            }
        }
        lines.sort(Comparator.comparingDouble((CompoundLine l) -> l.is().trading().equity()).reversed());

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ PROCENT SKŁADANY · %s · start %.0f USD, bez wpłat · zakupy %s ══%n",
                name.toUpperCase(Locale.ROOT), COMPOUND_CAPITAL, buyVariant.label()));
        s.append("zakup = % gotówki, sprzedaż = % BTC, wszystko w jednej puli; wynik = wartość puli na koniec okresu; ranking po " + AccumulationGridBacktest.selection().name() + "\n");
        s.append(String.format(Locale.ROOT, "%-15s %-22s %5s %5s", "kandydat", "sprzedaż", "zak.", "sprz."));
        for (PeriodDef p : periods) {
            s.append(String.format(Locale.ROOT, " | %-6s %8s %7s %8s %7s", p.name(), "wynik", "maxDD", "trzymaj", "DDtrz."));
        }
        s.append('\n');
        for (CompoundLine l : lines) {
            boolean only = l.sellFraction() == 0;
            s.append(String.format(Locale.ROOT, "%-15s %-22s %4.0f%% %4.0f%%", l.candidate().role(),
                    only ? "-" : l.candidate().row().variant.label(), l.buyFraction() * 100, l.sellFraction() * 100));
            for (PeriodDef p : periods) {
                CompoundingSimulator.Outcome o = l.outcomes().get(p.name());
                s.append(String.format(Locale.ROOT, " | %-6s %+7.1f%% %+6.1f%% %+7.1f%% %+6.1f%%", "",
                        o.trading().returnPct(o.initialCapital()), o.trading().maxDrawdownPct(),
                        o.buyAndHold().returnPct(o.initialCapital()), o.buyAndHold().maxDrawdownPct()));
            }
            s.append('\n');
        }
        log.info(s.toString());

        List<String> rows = new ArrayList<>();
        rows.add("candidate,sell_variant,buy_fraction,sell_fraction,period,end_usd,return_pct,max_drawdown_pct,btc,cash_usd,"
                + "buying_only_return_pct,buying_only_max_drawdown_pct,hold_return_pct,hold_max_drawdown_pct,buys,sells");
        for (CompoundLine l : lines) {
            for (PeriodDef p : periods) {
                CompoundingSimulator.Outcome o = l.outcomes().get(p.name());
                rows.add(String.format(Locale.ROOT, "%s,%s,%.2f,%.2f,%s,%.2f,%.3f,%.3f,%.8f,%.2f,%.3f,%.3f,%.3f,%.3f,%d,%d",
                        l.candidate().role(), l.sellFraction() == 0 ? "-" : l.candidate().row().variant.label(),
                        l.buyFraction(), l.sellFraction(), p.name(), o.trading().equity(), o.trading().returnPct(o.initialCapital()),
                        o.trading().maxDrawdownPct(), o.trading().btc(), o.trading().cash(),
                        o.buyingOnly().returnPct(o.initialCapital()), o.buyingOnly().maxDrawdownPct(),
                        o.buyAndHold().returnPct(o.initialCapital()), o.buyAndHold().maxDrawdownPct(), o.buys(), o.sells()));
            }
        }
        Path out = Paths.get("output/" + name + "_profit_taking_compounding.csv");
        Files.write(out, rows);
        log.info("Compounding table written to {}", out);
    }

    private static void report(String name, Variant buyVariant, List<Line> lines, List<PeriodDef> periods, int buyCount) {
        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ REALIZACJA ZYSKÓW · %s · zakupy %s (%d) + sprzedaże ══%n",
                name.toUpperCase(Locale.ROOT), buyVariant.label(), buyCount));
        s.append(String.format(Locale.ROOT, "budżet %.0f USD/mies.; sprzedaż = część posiadanego BTC; %.0f%% puli ze "
                        + "sprzedaży wraca przy każdym zakupie; ranking po " + AccumulationGridBacktest.selection().name()
                        + " (wartość portfela wobec samej akumulacji)%n",
                AccumulationGridBacktest.BUDGET.monthlyBudget(), reinvestShare * 100));
        s.append(String.format(Locale.ROOT, "%-16s %-22s %5s", "kandydat", "sprzedaż", "część"));
        for (PeriodDef p : periods) {
            s.append(String.format(Locale.ROOT, " | %-6s %8s %8s %5s %8s", p.name(), "vs hold", "BTC-ekw", "sprz.", "gotówka"));
        }
        s.append('\n');
        for (Line l : lines) {
            s.append(String.format(Locale.ROOT, "%-16s %-22s %4.0f%%", l.candidate().role(), l.candidate().row().variant.label(),
                    l.fraction() * 100));
            for (PeriodDef p : periods) {
                Outcome o = l.outcomes().get(p.name());
                s.append(String.format(Locale.ROOT, " | %-6s %+7.2f%% %+7.2f%% %5d %8.0f", "", o.vsHoldPct(),
                        o.btcEquivalentVsHoldPct(), o.sells(), o.cash()));
            }
            s.append('\n');
        }
        Line best = lines.getFirst();
        s.append(String.format(Locale.ROOT, "%nwybrany na " + AccumulationGridBacktest.selection().name() + ": %s %s, %.0f%% przy sprzedaży%n", best.candidate().role(),
                best.candidate().row().variant.label(), best.fraction() * 100));
        for (PeriodDef p : periods) {
            Outcome o = best.outcomes().get(p.name());
            s.append(String.format(Locale.ROOT, "  %-7s wpłacone %8.0f USD · portfel %9.0f USD (sama akumulacja %9.0f) · "
                            + "BTC %.4f (%.4f) · gotówka %.0f · %d sprzedaży, śr. cena %.0f%n",
                    p.name(), o.invested(), o.equity(), o.holdEquity(), o.btc(), o.holdBtc(), o.cash(), o.sells(), o.avgSellPrice()));
        }
        log.info(s.toString());
    }

    private static void writeCsv(Path out, List<Line> lines, List<PeriodDef> periods) throws java.io.IOException {
        List<String> rows = new ArrayList<>();
        rows.add("candidate,context,window,entry,context_above,window_above,sell_fraction,period,invested_usd,equity_usd,"
                + "hold_equity_usd,vs_hold_pct,btc,hold_btc,btc_equivalent_vs_hold_pct,cash_usd,sells,sold_usd,avg_sell_price,reinvested_usd");
        for (Line l : lines) {
            Variant v = l.candidate().row().variant;
            for (PeriodDef p : periods) {
                Outcome o = l.outcomes().get(p.name());
                rows.add(String.format(Locale.ROOT, "%s,%s,%s,%s,%.0f,%.0f,%.2f,%s,%.2f,%.2f,%.2f,%.3f,%.6f,%.6f,%.3f,%.2f,%d,%.2f,%.2f,%.2f",
                        l.candidate().role(), v.context(), v.window(), v.entry(), -v.contextBelow(), -v.windowBelow(),
                        l.fraction(), p.name(), o.invested(), o.equity(), o.holdEquity(), o.vsHoldPct(), o.btc(), o.holdBtc(),
                        o.btcEquivalentVsHoldPct(), o.cash(), o.sells(), o.soldUsd(), o.avgSellPrice(), o.reinvestedUsd()));
            }
        }
        Files.write(out, rows);
        log.info("Profit-taking table written to {}", out);
    }

    private static void exportPine(String name, Variant buyVariant, Result buys, Line best, List<PeriodDef> periods)
            throws java.io.IOException {
        Variant sell = best.candidate().row().variant;
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"Sprzedaż", String.format(Locale.ROOT, "%.0f%% posiadanego BTC, %.0f%% puli wraca przy zakupie",
                best.fraction() * 100, reinvestShare * 100)});
        for (PeriodDef p : periods) {
            Outcome o = best.outcomes().get(p.name());
            rows.add(new String[]{p.name() + " " + p.from() + "–" + p.toExclusive().minusMonths(1),
                    String.format(Locale.ROOT, "portfel %+.2f%% wobec samej akumulacji, %d sprzedaży", o.vsHoldPct(), o.sells())});
        }
        String slug = String.format(Locale.ROOT, "%s_%s_%s_%.0f_%.0f_%.0fpct", sell.context(), sell.window(), sell.entry(),
                -sell.contextBelow(), -sell.windowBelow(), best.fraction() * 100).toLowerCase(Locale.ROOT);
        String buySlug = String.format(Locale.ROOT, "%s_%s_%s_%.0f_%.0f", buyVariant.context(), buyVariant.window(),
                buyVariant.entry(), -buyVariant.contextBelow(), -buyVariant.windowBelow()).toLowerCase(Locale.ROOT);
        Path out = Paths.get("output/" + name + "_buy_" + buySlug + "_sell_" + slug + ".pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, buys.cycles(), buyVariant.config(), buyVariant.layers()),
                        new Track(Side.SELL, best.candidate().row().real().cycles(), sell.config(), sell.layers())),
                String.format(Locale.ROOT, "%s zakupy %s + sprzedaż %s", name.toUpperCase(Locale.ROOT),
                        buyVariant.label(), sell.label()), rows, out);
        log.info("Combined Pine written to {}", out);
    }
}
