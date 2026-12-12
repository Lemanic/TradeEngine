package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.AccumulationGridBacktest.GridData;
import pl.tradeengine.backtest.AccumulationGridBacktest.PeriodDef;
import pl.tradeengine.backtest.AccumulationGridBacktest.Row;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CompoundingSimulator;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Path;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Settings;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.Sizing;
import pl.tradeengine.backtest.accumulation.StopTradeSimulator.StopRule;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The buying winner traded with a stop loss, taking profit on the selling winner's signals — one compounding pot of
 * {@value #CAPITAL} USD, spot. Stops: a fixed percentage below the entry, or a multiple of ATR(14) on H4 or D1;
 * sizing: 1% of equity at risk per trade, or a fixed 10% of equity per entry; profit taken on sell signals, or
 * never (stop only). Ranked on the ranking period by the end value of the pot; buy-and-hold and buying-only
 * (25% of cash per buy, never selling) are shown beside it.
 *
 * <p>Usage: {@code StopTradeBacktest [asset|csvPath]}; periods as in {@link AccumulationGridBacktest}.
 */
@Slf4j
public class StopTradeBacktest {

    static final double CAPITAL = 1000;

    record Setup(StopRule stop, Sizing sizing, double sizingValue, boolean takeProfit) {
        String sizingLabel() {
            return sizing == Sizing.RISK ? String.format(Locale.ROOT, "ryzyko %.0f%%", sizingValue * 100)
                    : String.format(Locale.ROOT, "stałe %.0f%%", sizingValue * 100);
        }
    }

    record Result(Setup setup, Map<String, Outcome> outcomes) {}

    public static void main(String[] args) throws Exception {
        GridData data = AccumulationGridBacktest.load(args.length > 0 ? args[0] : "btc");
        String name = data.name() + AccumulationGridBacktest.periodsSuffix();
        Row buyRow = AccumulationGridBacktest.finalists(AccumulationGridBacktest.run(data, Side.BUY)).getFirst();
        Row sellRow = AccumulationGridBacktest.finalists(AccumulationGridBacktest.run(data, Side.SELL)).getFirst();
        List<Signal> buys = signals(buyRow);
        List<Signal> sells = signals(sellRow);

        List<PriceCandle> m5 = data.m5();
        Path path = new Path(m5.stream().mapToLong(c -> c.openTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToLong(c -> c.closeTime().toInstant().toEpochMilli()).toArray(),
                m5.stream().mapToDouble(c -> c.open().doubleValue()).toArray(),
                m5.stream().mapToDouble(c -> c.low().doubleValue()).toArray(),
                m5.stream().mapToDouble(c -> c.close().doubleValue()).toArray());

        List<StopRule> stops = new ArrayList<>();
        for (double pct : new double[]{3, 5, 8, 12}) {
            stops.add(StopTradeSimulator.percentStop(String.format(Locale.ROOT, "%.0f%% pod wejściem", pct), pct));
        }
        for (double k : new double[]{2, 3, 4}) {
            stops.add(atr(data, Timeframe.H4, k));
        }
        for (double k : new double[]{1, 1.5, 2}) {
            stops.add(atr(data, Timeframe.D1, k));
        }

        List<PeriodDef> periods = new ArrayList<>(AccumulationGridBacktest.PERIODS);
        if (periods.size() > 1) {
            periods.add(new PeriodDef("CAŁOŚĆ", periods.getFirst().from(), periods.getLast().toExclusive()));
        }
        String rank = AccumulationGridBacktest.selection().name();

        List<Result> results = new ArrayList<>();
        for (StopRule stop : stops) {
            for (Setup setup : List.of(new Setup(stop, Sizing.RISK, 0.01, true), new Setup(stop, Sizing.FIXED, 0.10, true),
                    new Setup(stop, Sizing.RISK, 0.01, false), new Setup(stop, Sizing.FIXED, 0.10, false))) {
                StopTradeSimulator sim = new StopTradeSimulator(new Settings(CAPITAL, setup.sizing(), setup.sizingValue()), path);
                Map<String, Outcome> by = new LinkedHashMap<>();
                for (PeriodDef p : periods) {
                    by.put(p.name(), sim.run(buys, setup.takeProfit() ? sells : List.of(), stop, p.from(), p.toExclusive()));
                }
                results.add(new Result(setup, by));
            }
        }
        results.sort(Comparator.comparingDouble((Result r) -> r.outcomes().get(rank).returnPct()).reversed());

        Map<String, CompoundingSimulator.Outcome> buyingOnly = new LinkedHashMap<>();
        CompoundingSimulator only = new CompoundingSimulator(new CompoundingSimulator.Settings(CAPITAL, 0.25, 0),
                data.scorerCandles(Timeframe.D1));
        for (PeriodDef p : periods) {
            buyingOnly.put(p.name(), only.run(buys, List.of(), p.from(), p.toExclusive()));
        }

        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ TRANSAKCJE ZE STOPEM · %s · zakupy %s, TP na sprzedaży %s · start %.0f USD, spot ══%n",
                name.toUpperCase(Locale.ROOT), buyRow.variant.label(), sellRow.variant.label(), CAPITAL));
        s.append("odniesienie:");
        for (PeriodDef p : periods) {
            Outcome any = results.getFirst().outcomes().get(p.name());
            CompoundingSimulator.Outcome bo = buyingOnly.get(p.name());
            s.append(String.format(Locale.ROOT, "  %s: trzymaj %+.1f%% (DD %.1f%%), tylko zakupy 25%% %+.1f%% (DD %.1f%%)",
                    p.name(), any.holdReturnPct(), any.holdMaxDrawdownPct(), bo.trading().returnPct(CAPITAL),
                    bo.trading().maxDrawdownPct()));
        }
        s.append(String.format(Locale.ROOT, "%nranking po %s; wynik = wartość puli na koniec, DD = najgłębsze obsunięcie, "
                + "ekspoz. = średnio %% kapitału w pozycjach%n", rank));
        s.append(String.format(Locale.ROOT, "%-22s %-11s %-4s", "stop", "wielkość", "TP"));
        for (PeriodDef p : periods) {
            s.append(String.format(Locale.ROOT, " | %-6s %8s %6s %5s %5s %6s %6s %5s %6s", p.name(), "wynik", "DD", "trans",
                    "wygr", "stop%", "śr.R", "PF", "ekspoz"));
        }
        s.append('\n');
        List<String> csv = new ArrayList<>();
        csv.add("stop,sizing,take_profit,period,return_pct,max_drawdown_pct,trades,win_rate_pct,stopped_pct,avg_r,profit_factor,"
                + "avg_exposure_pct,max_exposure_pct,capped_by_cash,hold_return_pct,hold_max_drawdown_pct");
        for (Result r : results) {
            s.append(String.format(Locale.ROOT, "%-22s %-11s %-4s", r.setup().stop().label(), r.setup().sizingLabel(),
                    r.setup().takeProfit() ? "tak" : "nie"));
            for (PeriodDef p : periods) {
                Outcome o = r.outcomes().get(p.name());
                s.append(String.format(Locale.ROOT, " | %-6s %+7.1f%% %5.1f%% %5d %4.0f%% %5.0f%% %+6.2f %5.2f %5.0f%%", "",
                        o.returnPct(), o.maxDrawdownPct(), o.closed().size(), o.winRatePct(), o.stoppedPct(), o.avgR(),
                        o.profitFactor(), o.avgExposurePct()));
                csv.add(String.format(Locale.ROOT, "%s,%s,%s,%s,%.3f,%.3f,%d,%.2f,%.2f,%.4f,%.4f,%.2f,%.2f,%d,%.3f,%.3f",
                        r.setup().stop().label(), r.setup().sizingLabel(), r.setup().takeProfit(), p.name(), o.returnPct(),
                        o.maxDrawdownPct(), o.closed().size(), o.winRatePct(), o.stoppedPct(), o.avgR(), o.profitFactor(),
                        o.avgExposurePct(), o.maxExposurePct(), o.cappedByCash(), o.holdReturnPct(), o.holdMaxDrawdownPct()));
            }
            s.append('\n');
        }
        log.info(s.toString());
        java.nio.file.Path out = Paths.get("output/" + name + "_stop_trades.csv");
        Files.write(out, csv);
        log.info("Stop-trade table written to {}", out);
    }

    private static List<Signal> signals(Row row) {
        return row.real().buys().stream().map(b -> new Signal(b.time().toInstant(), b.price())).toList();
    }

    private static StopRule atr(GridData data, Timeframe tf, double k) {
        List<PriceCandle> c = data.candles().get(tf);
        return StopTradeSimulator.atrStop(String.format(Locale.ROOT, "%.1f×ATR %s", k, tf),
                c.stream().mapToLong(x -> x.closeTime().toInstant().toEpochMilli()).toArray(),
                c.stream().mapToDouble(x -> x.high().doubleValue()).toArray(),
                c.stream().mapToDouble(x -> x.low().doubleValue()).toArray(),
                c.stream().mapToDouble(x -> x.close().doubleValue()).toArray(), 14, k);
    }
}
