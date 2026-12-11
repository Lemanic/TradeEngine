package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.AccumulationGridBacktest.GridData;
import pl.tradeengine.backtest.AccumulationGridBacktest.PeriodDef;
import pl.tradeengine.backtest.AccumulationGridBacktest.Row;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CompoundingSimulator.NumberedSignal;
import pl.tradeengine.backtest.accumulation.LeveragedAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.LeveragedAccumulationSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.LeveragedAccumulationSimulator.Settings;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Path;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Track;
import pl.tradeengine.domain.model.PriceCandle;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Accumulation without stops, in percent of equity, with borrowing up to an exposure cap — the buying winner's
 * signals buy, the selling winner's signals sell everything above a core. Per the brief: no cost of borrowing and
 * no liquidation (the closest call is still reported). Grid: buy sizing (equal {@link #EQUAL} or the
 * {@link #LADDER} by number within the cycle) × cap {@link #CAPS} × core {@link #CORES}; a core of 1 never
 * sells. Ranked on the ranking period by the end value of a {@value #CAPITAL} USD pot.
 *
 * <p>Usage: {@code LeveragedAccumulationBacktest [asset|csvPath]}; periods as in {@link AccumulationGridBacktest}.
 */
@Slf4j
public class LeveragedAccumulationBacktest {

    static final double CAPITAL = 1000;
    static final double[] EQUAL = {0.05, 0.10, 0.20};
    static final double[] LADDER = {0.05, 0.10, 0.20};
    static final double[] CAPS = {1.0, 1.5, 2.0};
    static final double[] CORES = {0, 0.3, 0.5, 0.7, 1.0};

    record Setup(String sizing, double buyFraction, double[] ladder, double cap, double core) {}

    record Result(Setup setup, Map<String, Outcome> outcomes) {}

    public static void main(String[] args) throws Exception {
        GridData data = AccumulationGridBacktest.load(args.length > 0 ? args[0] : "btc");
        String name = data.name() + AccumulationGridBacktest.periodsSuffix();
        Row buyRow = AccumulationGridBacktest.finalists(AccumulationGridBacktest.run(data, Side.BUY)).getFirst();
        Row sellRow = AccumulationGridBacktest.finalists(AccumulationGridBacktest.run(data, Side.SELL)).getFirst();
        List<NumberedSignal> buys = buyRow.result.buys().stream()
                .map(b -> new NumberedSignal(new Signal(b.time().toInstant(), b.price()), b.number())).toList();
        List<Signal> sells = sellRow.real().buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();

        List<PriceCandle> m5 = data.m5();
        Path path = new Path(m5.stream().mapToLong(c -> c.openTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToDouble(c -> c.open().doubleValue()).toArray(),
                m5.stream().mapToDouble(c -> c.low().doubleValue()).toArray(),
                m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray());

        List<PeriodDef> periods = new ArrayList<>(AccumulationGridBacktest.PERIODS);
        if (periods.size() > 1) {
            periods.add(new PeriodDef("CAŁOŚĆ", periods.getFirst().from(), periods.getLast().toExclusive()));
        }
        String rank = AccumulationGridBacktest.selection().name();

        List<Setup> setups = new ArrayList<>();
        for (double cap : CAPS) {
            for (double core : CORES) {
                for (double f : EQUAL) {
                    setups.add(new Setup(String.format(Locale.ROOT, "równo %.0f%%", f * 100), f, null, cap, core));
                }
                setups.add(new Setup("drabinka 5/10/20", 0.10, LADDER, cap, core));
            }
        }
        List<Result> results = new ArrayList<>();
        for (Setup st : setups) {
            LeveragedAccumulationSimulator sim = new LeveragedAccumulationSimulator(
                    new Settings(CAPITAL, st.buyFraction(), st.cap(), st.core(), 0, 0, st.ladder()), path);
            Map<String, Outcome> by = new LinkedHashMap<>();
            for (PeriodDef p : periods) {
                by.put(p.name(), sim.runNumbered(buys, st.core() >= 1 ? List.of() : sells, p.from(), p.toExclusive()));
            }
            results.add(new Result(st, by));
        }
        results.sort(Comparator.comparingDouble((Result r) -> r.outcomes().get(rank).returnPct()).reversed());

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ LEWAR DO LIMITU, BEZ STOPU · %s · zakupy %s, sprzedaż ponad core na %s · start %.0f USD ══%n",
                name.toUpperCase(Locale.ROOT), buyRow.variant.label(), sellRow.variant.label(), CAPITAL));
        s.append("bez kosztu lewara i bez likwidacji (na życzenie); „margines” = najniższy kapitał / pozycja w dołku — przy 2x "
                + "likwidacja na giełdzie byłaby przy ~1–2%\n");
        s.append("odniesienie (trzymaj):");
        for (PeriodDef p : periods) {
            Outcome any = results.getFirst().outcomes().get(p.name());
            s.append(String.format(Locale.ROOT, "  %s %+.1f%% (DD %.1f%%)", p.name(), any.holdReturnPct(), any.holdMaxDrawdownPct()));
        }
        s.append(String.format(Locale.ROOT, "%nranking po %s%n", rank));
        s.append(String.format(Locale.ROOT, "%-17s %5s %5s", "zakupy", "limit", "core"));
        for (PeriodDef p : periods) {
            s.append(String.format(Locale.ROOT, " | %-6s %9s %7s %7s %6s %7s", p.name(), "wynik", "DD", "wynik/DD", "ekspoz", "margines"));
        }
        s.append('\n');
        List<String> csv = new ArrayList<>();
        csv.add("sizing,cap,core,period,return_pct,max_drawdown_pct,avg_exposure,max_exposure,min_margin_ratio,buys,sells,"
                + "hold_return_pct,hold_max_drawdown_pct");
        for (Result r : results) {
            Setup st = r.setup();
            s.append(String.format(Locale.ROOT, "%-17s %4.1fx %4.0f%%", st.sizing(), st.cap(), st.core() * 100));
            for (PeriodDef p : periods) {
                Outcome o = r.outcomes().get(p.name());
                s.append(String.format(Locale.ROOT, " | %-6s %+8.1f%% %6.1f%% %7.1f %5.2fx %6.1f%%", "", o.returnPct(),
                        o.maxDrawdownPct(), o.returnPct() / Math.max(1e-9, -o.maxDrawdownPct()), o.avgExposure(),
                        o.minMarginRatio() * 100));
                csv.add(String.format(Locale.ROOT, "%s,%.1f,%.2f,%s,%.3f,%.3f,%.4f,%.4f,%.5f,%d,%d,%.3f,%.3f", st.sizing(),
                        st.cap(), st.core(), p.name(), o.returnPct(), o.maxDrawdownPct(), o.avgExposure(), o.maxExposureUsed(),
                        o.minMarginRatio(), o.buys(), o.sells(), o.holdReturnPct(), o.holdMaxDrawdownPct()));
            }
            s.append('\n');
        }
        log.info(s.toString());
        java.nio.file.Path out = Paths.get("output/" + name + "_leverage.csv");
        Files.write(out, csv);
        log.info("Leverage table written to {}", out);
        exportPine(name, buyRow, sellRow, results.getFirst(), periods);
    }

    /** The ranking winner on a chart: its buy signals and, unless the core is everything, its sell signals. */
    private static void exportPine(String name, Row buyRow, Row sellRow, Result best, List<PeriodDef> periods)
            throws java.io.IOException {
        Setup st = best.setup();
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"Lewar", String.format(Locale.ROOT, "%s kapitału na zakup, limit %.1fx, core %.0f%%, "
                + "bez kosztu lewara i likwidacji", st.sizing(), st.cap(), st.core() * 100)});
        for (PeriodDef p : periods) {
            Outcome o = best.outcomes().get(p.name());
            rows.add(new String[]{p.name() + " " + AccumulationGridBacktest.span(p), String.format(Locale.ROOT,
                    "%+.0f%% (trzymaj %+.0f%%), DD %.0f%%, margines min. %.1f%%", o.returnPct(), o.holdReturnPct(),
                    o.maxDrawdownPct(), o.minMarginRatio() * 100)});
        }
        List<Track> tracks = new ArrayList<>();
        tracks.add(new Track(Side.BUY, buyRow.result.cycles(), buyRow.variant.config(), buyRow.variant.layers()));
        if (st.core() < 1) {
            tracks.add(new Track(Side.SELL, sellRow.real().cycles(), sellRow.variant.config(), sellRow.variant.layers()));
        }
        String sizing = st.ladder() != null ? "ladder5-10-20" : String.format(Locale.ROOT, "equal%.0fpct", st.buyFraction() * 100);
        java.nio.file.Path out = Paths.get(String.format(Locale.ROOT, "output/%s_leverage_best_%s_%.1fx_core%.0f.pine",
                name, sizing, st.cap(), st.core() * 100));
        new AccumulationPineExporter().export(tracks, String.format(Locale.ROOT, "%s lewar %.1fx %s core %.0f%%",
                name.toUpperCase(Locale.ROOT), st.cap(), st.sizing(), st.core() * 100), rows, out);
        log.info("Leverage Pine written to {}", out);
    }
}
