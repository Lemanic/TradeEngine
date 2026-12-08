package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Alert;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Mss;
import pl.tradeengine.backtest.export.ConfluencePineExporter;
import pl.tradeengine.backtest.export.TradeReportWriter;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.backtest.structure.MarketStructureTracker;
import pl.tradeengine.backtest.structure.StructureEvent;
import pl.tradeengine.backtest.structure.StructureEventType;
import pl.tradeengine.backtest.structure.Trend;
import pl.tradeengine.backtest.trade.HtfFvgTracker;
import pl.tradeengine.backtest.trade.LongTradePlanner;
import pl.tradeengine.backtest.trade.MarketEntryTrader;
import pl.tradeengine.backtest.trade.PartialHour;
import pl.tradeengine.backtest.trade.SignalPlan;
import pl.tradeengine.backtest.trade.TargetSelection;
import pl.tradeengine.backtest.trade.Trade;
import pl.tradeengine.backtest.trade.TradeStatistics;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.indicator.WavetrendDivergenceDetector;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.ATR_PERIOD;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.DEFAULT_TARGET_TIMEFRAMES;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.INITIAL_CAPITAL;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.LEG_LOOKBACK;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.MIN_REWARD_TO_RISK;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.RISK_PER_TRADE;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.SL_LOOKBACK;

/**
 * Long-only: a single bullish H1 divergence ("Wavetrend in Dynamic Zones", the algorithm the live TV
 * alerts came from — {@link WavetrendDivergenceDetector}) plus a bullish MSS on M15 and on H1, both
 * within {@code window} of the divergence, before or after it, in any order
 * ({@link DivergenceMssConfluence}). MSS come from {@link MarketStructureTracker} in its main
 * {@code inner} variant, one tracker per timeframe.
 *
 * <p>The trade follows the DOUBLE_DIVERGENCE rules ({@link DoubleDivergenceTradeBacktest}): SL beyond the
 * lowest low of the last {@value DoubleDivergenceTradeBacktest#SL_LOOKBACK} H1 bars, TP at the far edge of
 * the highest open bearish FVG of the current leg (H4, then H1), at least
 * {@value DoubleDivergenceTradeBacktest#MIN_REWARD_TO_RISK} R, 1% risk, one position at a time, market entry
 * at the open of the M15 bar after the alert. The alert can fire mid-hour (on an M15 MSS), so the planner
 * sees the closed H1 bars plus the hour so far built from M15 — only what was known at that moment.
 *
 * <p>Usage: {@code DivergenceMssBacktest [windowHours] [breakEvenAtR] [asset] [from=YYYY-MM-DD]
 * [to=YYYY-MM-DD]}; defaults 4, 0, btc, all data. Reads {@code data/{asset}_{m15,h1,h4}.csv} and writes
 * {@code output/{asset}_div_mss_w{N}h…} as .html, .csv, _signals.csv and .pine. Also logs one summary
 * line per window in {@link #WINDOW_SWEEP}, so the chosen window can be compared with its neighbours.
 */
@Slf4j
public class DivergenceMssBacktest {

    static final List<Integer> WINDOW_SWEEP = List.of(1, 2, 4, 6, 8, 12, 24, 36);

    record Result(List<Trade> trades, List<SignalPlan> signals, List<Alert> alerts) {
    }

    public static void main(String[] args) throws IOException {
        int windowHours = args.length > 0 ? Integer.parseInt(args[0]) : 4;
        double breakEvenAtR = args.length > 1 ? Double.parseDouble(args[1]) : 0;
        String asset = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "btc";
        List<String> flags = args.length > 3 ? List.of(args).subList(3, args.length) : List.of();
        ZonedDateTime from = dateFlag(flags, "from=");
        ZonedDateTime to = dateFlag(flags, "to=");

        Symbol symbol = new Symbol(asset.toUpperCase(Locale.ROOT));
        HistoricalCandleLoader loader = new HistoricalCandleLoader();
        String data = "data/" + asset + "_";
        List<PriceCandle> m15 = loader.loadFromCsv(Paths.get(data + "m15.csv"), symbol, Timeframe.M15);
        List<PriceCandle> h1 = loader.loadFromCsv(Paths.get(data + "h1.csv"), symbol, Timeframe.H1);
        List<PriceCandle> htf = new ArrayList<>(h1);
        htf.addAll(loader.loadFromCsv(Paths.get(data + "h4.csv"), symbol, Timeframe.H4));
        htf.sort(Comparator.comparing(PriceCandle::closeTime));
        LongTradePlanner planner = new LongTradePlanner(SL_LOOKBACK, LEG_LOOKBACK, MIN_REWARD_TO_RISK,
                DEFAULT_TARGET_TIMEFRAMES, 0, ATR_PERIOD, TargetSelection.HIGHEST);

        for (int w : WINDOW_SWEEP) {
            Result r = run(m15, h1, htf, planner, Duration.ofHours(w), breakEvenAtR, from, to);
            TradeStatistics s = TradeStatistics.of(r.trades(), INITIAL_CAPITAL);
            log.info(String.format(Locale.ROOT,
                    "window ±%2dh | alerts %4d | trades %4d | win %5.1f%% | PF %5.2f | avg R %5.2f | net %7.1f%% | max DD %5.1f%%",
                    w, r.alerts().size(), s.trades(), s.winRatePct(), s.profitFactor(), s.avgR(), s.returnPct(),
                    s.maxDrawdownPct()));
        }

        Duration window = Duration.ofHours(windowHours);
        Result result = run(m15, h1, htf, planner, window, breakEvenAtR, from, to);
        TradeStatistics stats = TradeStatistics.of(result.trades(), INITIAL_CAPITAL);

        String variant = "w" + windowHours + "h"
                + (breakEvenAtR > 0 ? String.format(Locale.ROOT, "_be%.1fr", breakEvenAtR) : "")
                + (from != null || to != null
                        ? "_" + (from == null ? "start" : from.toLocalDate()) + "_" + (to == null ? "end" : to.toLocalDate())
                        : "");
        String base = "output/" + asset + "_div_mss_" + variant;
        String title = symbol.code() + " div H1 + MSS M15 & H1 ±" + windowHours + "h · long";
        String settings = String.format(Locale.ROOT,
                "%s %s → %s · bullish H1 divergence (Wavetrend in Dynamic Zones, single) + bullish MSS on M15 and H1 "
                        + "(structure variant inner), each within ±%dh of the divergence, any order · alert when the last "
                        + "of the three closes · capital $%,.0f · risk %.1f%% · SL beyond the low of %d H1 bars · "
                        + "TP = far edge of the highest open FVG in the leg (H4, then H1; leg = %d bars) · min R:R %.1f%s · "
                        + "market entry at the next M15 open · one position at a time · no fees",
                symbol.code(), from != null ? from.toLocalDate() : m15.getFirst().openTime().toLocalDate(),
                to != null ? to.toLocalDate() : m15.getLast().closeTime().toLocalDate(), windowHours,
                INITIAL_CAPITAL, RISK_PER_TRADE * 100, SL_LOOKBACK, LEG_LOOKBACK, MIN_REWARD_TO_RISK,
                breakEvenAtR > 0 ? String.format(Locale.ROOT, " · SL to entry after +%.1fR", breakEvenAtR) : "");

        TradeReportWriter report = new TradeReportWriter();
        report.writeTradesCsv(result.trades(), Paths.get(base + ".csv"));
        report.writeSignalsCsv(result.signals(), Paths.get(base + "_signals.csv"));
        report.writeHtml(title, settings, stats, result.trades(), result.signals(), Paths.get(base + ".html"));
        new ConfluencePineExporter().export(result.alerts(), result.signals(), result.trades(), stats,
                windowHours, title, Paths.get(base + ".pine"));

        log.info("{} | alerts {} | trades {} | win rate {}% | PF {} | net {}% | max DD {}% | avg R {}",
                title, result.alerts().size(), stats.trades(), fmt(stats.winRatePct()), fmt(stats.profitFactor()),
                fmt(stats.returnPct()), fmt(stats.maxDrawdownPct()), fmt(stats.avgR()));
    }

    /**
     * Replays M15 as the clock. After each M15 bar closes, every H1 and H4 candle closed by then is
     * applied; events of that moment go to the confluence, and an alert places a market order for the
     * next M15 open. Alerts outside {@code [from, to)} still feed the confluence but are not traded.
     */
    static Result run(List<PriceCandle> m15, List<PriceCandle> h1, List<PriceCandle> htfByCloseTime,
                      LongTradePlanner planner, Duration window, double breakEvenAtR,
                      ZonedDateTime from, ZonedDateTime to) {
        DivergenceMssConfluence confluence = new DivergenceMssConfluence(window);
        MarketStructureTracker structureM15 = new MarketStructureTracker(false, true);
        MarketStructureTracker structureH1 = new MarketStructureTracker(false, true);
        WaveTrendIndicator waveTrend = new WaveTrendIndicator(9, 12, 3);
        WavetrendDivergenceDetector divergences = new WavetrendDivergenceDetector();
        HtfFvgTracker targets = new HtfFvgTracker();

        List<Alert> alerts = new ArrayList<>();
        MarketEntryTrader trader = new MarketEntryTrader(INITIAL_CAPITAL, RISK_PER_TRADE, breakEvenAtR);
        int h1Index = 0, htfIndex = 0;
        PartialHour hour = new PartialHour(LEG_LOOKBACK + 50);

        for (PriceCandle bar : m15) {
            trader.onBar(bar);

            // The bar has closed: bring everything up to this moment, collecting its alerts.
            ZonedDateTime now = bar.closeTime();
            List<Alert> fired = new ArrayList<>();
            targets.onPrice(bar.high().doubleValue());
            hour.add(bar);
            bullishMss(structureM15.onCandle(bar), Timeframe.M15).ifPresent(m -> confluence.onLowerTfMss(m).ifPresent(fired::add));
            while (htfIndex < htfByCloseTime.size() && !htfByCloseTime.get(htfIndex).closeTime().isAfter(now)) {
                targets.onHtfCandle(htfByCloseTime.get(htfIndex++));
            }
            while (h1Index < h1.size() && !h1.get(h1Index).closeTime().isAfter(now)) {
                PriceCandle candle = h1.get(h1Index++);
                hour.reset();
                double wt1 = waveTrend.next(hlc3(candle)).wt1();
                divergences.next(wt1, candle.high().doubleValue(), candle.low().doubleValue())
                        .filter(d -> d.direction() == Direction.LONG)
                        .ifPresent(d -> confluence.onDivergence(
                                new DivergenceMssConfluence.Divergence(candle.closeTime(), candle.low().doubleValue()))
                                .ifPresent(fired::add));
                bullishMss(structureH1.onCandle(candle), Timeframe.H1).ifPresent(m -> confluence.onHigherTfMss(m).ifPresent(fired::add));
            }

            // One moment gives one trade, however many events completed in it.
            Optional<Alert> alert = fired.stream().reduce((a, b) -> b);
            boolean tradable = (from == null || !now.isBefore(from)) && (to == null || now.isBefore(to));
            if (alert.isEmpty() || !tradable) {
                continue;
            }
            alerts.add(alert.get());
            List<PriceCandle> known = hour.view(h1, h1Index);
            trader.onSignal(planner.plan(known, known.size() - 1, targets.openZones()));
        }

        trader.finish(m15.getLast());
        return new Result(trader.trades(), trader.signals(), alerts);
    }

    /** The tracker stamps events with the bar's open; the confluence works on closes. */
    private static Optional<Mss> bullishMss(List<StructureEvent> events, Timeframe timeframe) {
        return events.stream()
                .filter(e -> e.type() == StructureEventType.MSS && e.trend() == Trend.UP)
                .map(e -> new Mss(e.time().plus(timeframe.getDuration()), e.level(), e.levelTime()))
                .findFirst();
    }

    private static BigDecimal hlc3(PriceCandle c) {
        return c.high().add(c.low()).add(c.close()).divide(BigDecimal.valueOf(3), MathContext.DECIMAL64);
    }

    private static ZonedDateTime dateFlag(List<String> flags, String name) {
        return flags.stream().filter(f -> f.startsWith(name)).findFirst()
                .map(f -> LocalDate.parse(f.substring(name.length())).atStartOfDay(ZoneOffset.UTC))
                .orElse(null);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
