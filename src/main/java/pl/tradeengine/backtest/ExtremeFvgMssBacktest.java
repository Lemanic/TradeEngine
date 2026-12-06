package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Mss;
import pl.tradeengine.backtest.confluence.ExtremeFvgTouchTracker;
import pl.tradeengine.backtest.confluence.ExtremeFvgTouchTracker.Touch;
import pl.tradeengine.backtest.export.ExtremeFvgPineExporter;
import pl.tradeengine.backtest.export.TradeReportWriter;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.backtest.structure.MarketStructureTracker;
import pl.tradeengine.backtest.structure.StructureEventType;
import pl.tradeengine.backtest.structure.Trend;
import pl.tradeengine.backtest.trade.HtfFvgTracker;
import pl.tradeengine.backtest.trade.LongTradePlanner;
import pl.tradeengine.backtest.trade.MarketEntryTrader;
import pl.tradeengine.backtest.trade.PartialHour;
import pl.tradeengine.backtest.trade.TargetSelection;
import pl.tradeengine.backtest.trade.TradeStatistics;
import pl.tradeengine.backtest.trade.Trade;
import pl.tradeengine.backtest.trade.SignalPlan;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.io.IOException;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.ATR_PERIOD;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.DEFAULT_TARGET_TIMEFRAMES;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.INITIAL_CAPITAL;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.LEG_LOOKBACK;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.MIN_REWARD_TO_RISK;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.RISK_PER_TRADE;
import static pl.tradeengine.backtest.DoubleDivergenceTradeBacktest.SL_LOOKBACK;

/**
 * Long-only: price reaches the extreme bearish FVG of a move down on H1 or H4
 * ({@link ExtremeFvgTouchTracker}), and the next bullish M15 MSS ({@link MarketStructureTracker}, main
 * {@code inner} variant) is the alert. There is no time limit: a reached zone waits for the MSS however
 * long it takes, and one MSS answers every zone reached since the previous alert.
 *
 * <p>The trade follows the DOUBLE_DIVERGENCE rules, as in {@link DivergenceMssBacktest}: SL beyond the
 * lowest low of the last {@value DoubleDivergenceTradeBacktest#SL_LOOKBACK} H1 bars (the hour in progress
 * included), TP at the far edge of the highest open bearish FVG of the leg (H4, then H1), at least
 * {@value DoubleDivergenceTradeBacktest#MIN_REWARD_TO_RISK} R, 1% risk, one position at a time, market entry
 * at the next M15 open.
 *
 * <p>Usage: {@code ExtremeFvgMssBacktest [breakEvenAtR] [asset] [from=YYYY-MM-DD] [to=YYYY-MM-DD]};
 * defaults 0, btc, all data. Reads {@code data/{asset}_{m15,h1,h4}.csv} and writes
 * {@code output/{asset}_extreme_fvg_mss…} as .html, .csv, _signals.csv and .pine.
 */
@Slf4j
public class ExtremeFvgMssBacktest {

    /** The bullish M15 MSS and every extreme FVG reached since the previous alert, oldest first. */
    public record Alert(ZonedDateTime time, List<Touch> touches, Mss mss) {
    }

    record Result(List<Trade> trades, List<SignalPlan> signals, List<Alert> alerts) {
    }

    public static void main(String[] args) throws IOException {
        double breakEvenAtR = args.length > 0 ? Double.parseDouble(args[0]) : 0;
        String asset = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "btc";
        List<String> flags = args.length > 2 ? List.of(args).subList(2, args.length) : List.of();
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

        Result result = run(m15, h1, htf, planner, breakEvenAtR, from, to);
        TradeStatistics stats = TradeStatistics.of(result.trades(), INITIAL_CAPITAL);

        String variant = (breakEvenAtR > 0 ? String.format(Locale.ROOT, "_be%.1fr", breakEvenAtR) : "")
                + (from != null || to != null
                        ? "_" + (from == null ? "start" : from.toLocalDate()) + "_" + (to == null ? "end" : to.toLocalDate())
                        : "");
        String base = "output/" + asset + "_extreme_fvg_mss" + variant;
        String title = symbol.code() + " extreme FVG H1/H4 + MSS M15 · long";
        String settings = String.format(Locale.ROOT,
                "%s %s → %s · price reaches the extreme (lowest) bearish FVG of a move down on H1 or H4, then the next "
                        + "bullish MSS on M15 (structure variant inner) is the alert, with no time limit · capital $%,.0f · "
                        + "risk %.1f%% · SL beyond the low of %d H1 bars · TP = far edge of the highest open FVG in the leg "
                        + "(H4, then H1; leg = %d bars) · min R:R %.1f%s · market entry at the next M15 open · "
                        + "one position at a time · no fees",
                symbol.code(), from != null ? from.toLocalDate() : m15.getFirst().openTime().toLocalDate(),
                to != null ? to.toLocalDate() : m15.getLast().closeTime().toLocalDate(),
                INITIAL_CAPITAL, RISK_PER_TRADE * 100, SL_LOOKBACK, LEG_LOOKBACK, MIN_REWARD_TO_RISK,
                breakEvenAtR > 0 ? String.format(Locale.ROOT, " · SL to entry after +%.1fR", breakEvenAtR) : "");

        TradeReportWriter report = new TradeReportWriter();
        report.writeTradesCsv(result.trades(), Paths.get(base + ".csv"));
        report.writeSignalsCsv(result.signals(), Paths.get(base + "_signals.csv"));
        report.writeHtml(title, settings, stats, result.trades(), result.signals(), Paths.get(base + ".html"));
        new ExtremeFvgPineExporter().export(result.alerts(), result.signals(), result.trades(), stats, title,
                Paths.get(base + ".pine"));

        long touches = result.alerts().stream().mapToLong(a -> a.touches().size()).sum();
        log.info("{} | alerts {} (from {} reached zones) | trades {} | win rate {}% | PF {} | net {}% | max DD {}% | avg R {}",
                title, result.alerts().size(), touches, stats.trades(), fmt(stats.winRatePct()),
                fmt(stats.profitFactor()), fmt(stats.returnPct()), fmt(stats.maxDrawdownPct()), fmt(stats.avgR()));
    }

    /**
     * Replays M15 as the clock. After each M15 bar closes, the H1 and H4 candles closed by then report
     * their reached zones, then this bar's MSS (if any) answers every zone waiting — including one reached
     * on an H1/H4 bar closing at the same moment.
     */
    static Result run(List<PriceCandle> m15, List<PriceCandle> h1, List<PriceCandle> htfByCloseTime,
                      LongTradePlanner planner, double breakEvenAtR, ZonedDateTime from, ZonedDateTime to) {
        MarketStructureTracker structureM15 = new MarketStructureTracker(false, true);
        Map<Timeframe, ExtremeFvgTouchTracker> extremes = new EnumMap<>(Timeframe.class);
        HtfFvgTracker targets = new HtfFvgTracker();
        MarketEntryTrader trader = new MarketEntryTrader(INITIAL_CAPITAL, RISK_PER_TRADE, breakEvenAtR);
        PartialHour hour = new PartialHour(LEG_LOOKBACK + 50);

        List<Alert> alerts = new ArrayList<>();
        List<Touch> waiting = new ArrayList<>();
        int htfIndex = 0, h1Closed = 0;

        for (PriceCandle bar : m15) {
            trader.onBar(bar);

            ZonedDateTime now = bar.closeTime();
            targets.onPrice(bar.high().doubleValue());
            hour.add(bar);
            Optional<Mss> mss = structureM15.onCandle(bar).stream()
                    .filter(e -> e.type() == StructureEventType.MSS && e.trend() == Trend.UP)
                    .map(e -> new Mss(now, e.level(), e.levelTime()))
                    .findFirst();
            while (htfIndex < htfByCloseTime.size() && !htfByCloseTime.get(htfIndex).closeTime().isAfter(now)) {
                PriceCandle candle = htfByCloseTime.get(htfIndex++);
                targets.onHtfCandle(candle);
                if (candle.timeframe() == Timeframe.H1) {
                    h1Closed++;
                    hour.reset();
                }
                // H4 history starts years before M15: zones reached before the clock starts never wait.
                extremes.computeIfAbsent(candle.timeframe(), tf -> new ExtremeFvgTouchTracker())
                        .onCandle(candle)
                        .filter(t -> !t.time().isBefore(m15.getFirst().closeTime()))
                        .ifPresent(waiting::add);
            }

            if (mss.isEmpty() || waiting.isEmpty()) {
                continue;
            }
            Alert alert = new Alert(now, List.copyOf(waiting), mss.get());
            waiting.clear();
            boolean tradable = (from == null || !now.isBefore(from)) && (to == null || now.isBefore(to));
            if (!tradable) {
                continue;
            }
            alerts.add(alert);
            List<PriceCandle> known = hour.view(h1, h1Closed);
            trader.onSignal(planner.plan(known, known.size() - 1, targets.openZones()));
        }

        trader.finish(m15.getLast());
        return new Result(trader.trades(), trader.signals(), alerts);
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
