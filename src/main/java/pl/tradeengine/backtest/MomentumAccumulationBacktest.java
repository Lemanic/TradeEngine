package pl.tradeengine.backtest;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.util.PriceCandleUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Momentum accumulation, buys only: H4 wt1 below -50 opens a cycle, H1 wt1 below -60 opens a buy
 * window, an M5 trough buys. See {@link MomentumAccumulationSimulator} for the exact rules. Nothing is
 * sold and nothing is scored — the output is there to be checked by eye on TradingView.
 *
 * <p>Usage: {@code MomentumAccumulationBacktest [asset|csvPath] [contextBelow] [windowBelow] [minDropPct]
 * [contextBarsAfterTrough]}; defaults {@code btc}, -50, -60, 1, 3. {@code btc} reads
 * {@code data/btc_m5.csv} (CRYPTO:BTCUSD from TradingView); H1 and H4 are built from that same M5,
 * so all three timeframes come from one feed. The first {@value #WARM_UP} H4 candles (and every M5
 * and H1 candle closing before the last of them) only warm the indicators up.
 *
 * <p>Writes {@code output/<name>_momentum_accumulation.pine} (markers) and
 * {@code output/<name>_momentum_accumulation_buys.csv}.
 */
@Slf4j
public class MomentumAccumulationBacktest {

    private static final int WARM_UP = 200;
    private static final Config DEFAULTS = new Config(-50, -60, 1, 3);
    private static final DateTimeFormatter WARSAW = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.of("Europe/Warsaw"));

    public static void main(String[] args) throws Exception {
        String arg = args.length > 0 ? args[0] : "btc";
        Path file = arg.endsWith(".csv") ? Paths.get(arg) : Paths.get("data/" + arg.toLowerCase(Locale.ROOT) + "_m5.csv");
        String name = file.getFileName().toString().replace(".csv", "").replace("_m5", "");
        Config config = new Config(
                args.length > 1 ? Double.parseDouble(args[1]) : DEFAULTS.contextBelow(),
                args.length > 2 ? Double.parseDouble(args[2]) : DEFAULTS.windowBelow(),
                args.length > 3 ? Double.parseDouble(args[3]) : DEFAULTS.minDropPct(),
                args.length > 4 ? Integer.parseInt(args[4]) : DEFAULTS.contextBarsAfterTrough());

        Symbol symbol = new Symbol(name.toUpperCase(Locale.ROOT));
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(file, symbol, Timeframe.M5);
        List<PriceCandle> h1 = CandleResampler.resample(m5, Timeframe.H1);
        List<PriceCandle> h4 = CandleResampler.resample(m5, Timeframe.H4);
        if (h4.size() <= WARM_UP) {
            throw new IllegalStateException("need more than " + WARM_UP + " H4 candles, got " + h4.size());
        }
        ZonedDateTime from = h4.get(WARM_UP).closeTime();

        Result result = new MomentumAccumulationSimulator(config)
                .run(bars(m5, from), bars(h1, from), bars(h4, from));

        report(name, config, from, m5.getLast().closeTime(), result);
        String base = "output/" + name + "_momentum_accumulation" + suffix(config);
        Path pine = Paths.get(base + ".pine");
        Files.createDirectories(pine.getParent());
        new AccumulationPineExporter().export(result.cycles(), config, new AccumulationPineExporter.Layers("H4", "H1", "M5"),
                name.toUpperCase(Locale.ROOT) + " akumulacja momentum (backtest" + suffix(config).replace('_', ' ') + ")", pine);
        writeBuys(Paths.get(base + "_buys.csv"), result);
        writeCycles(Paths.get(base + "_cycles.csv"), result);
    }

    /** Empty for the default rules, so their files keep their names; otherwise every parameter, e.g. {@code _h4-30_h1-60_drop1_n3}. */
    private static String suffix(Config c) {
        if (c.equals(DEFAULTS)) {
            return "";
        }
        return String.format(Locale.ROOT, "_h4%s_h1%s_drop%s_n%d", num(c.contextBelow()), num(c.windowBelow()), num(c.minDropPct()),
                c.contextBarsAfterTrough());
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static void writeCycles(Path out, Result r) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("cycle,start_utc,h4_trough_utc,end_utc,start_h4_wt1,lowest_h4_wt1,buys,high,low");
        for (Cycle c : r.cycles()) {
            lines.add(String.format(Locale.ROOT, "%d,%s,%s,%s,%.1f,%.1f,%d,%s,%s", c.number(), c.start().toInstant(),
                    c.contextTrough() == null ? "" : c.contextTrough().toInstant(), c.end() == null ? "" : c.end().toInstant(),
                    c.startContextWt1(), c.lowestContextWt1(), c.buys().size(), fmt(c.high()), fmt(c.low())));
        }
        Files.write(out, lines);
        log.info("Cycles written to {}", out);
    }

    /** WaveTrend over the whole series, then only the candles closing at or after {@code from}. */
    private static List<Bar> bars(List<PriceCandle> candles, ZonedDateTime from) {
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        List<Bar> bars = new ArrayList<>();
        for (PriceCandle c : candles) {
            WaveTrendIndicator.WaveTrendResult w = wt.next(PriceCandleUtils.hlc3(c));
            if (!c.closeTime().isBefore(from)) {
                bars.add(new Bar(c.openTime(), c.closeTime(), c.high().doubleValue(), c.low().doubleValue(),
                        c.close().doubleValue(), w.wt1(), w.wt2(), w.crossUp(), w.crossDown()));
            }
        }
        return bars;
    }

    private static void report(String name, Config c, ZonedDateTime from, ZonedDateTime to, Result r) {
        List<Cycle> cycles = r.cycles();
        long empty = cycles.stream().filter(x -> x.buys().isEmpty()).count();
        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "%n══ AKUMULACJA MOMENTUM · %s · %s → %s ══%n",
                name.toUpperCase(Locale.ROOT), from.toLocalDate(), to.toLocalDate()));
        s.append(String.format(Locale.ROOT, "reguły   H4 wt1 < %.0f → cykl, H1 wt1 < %.0f → okno, dołek M5 → zakup, "
                + "kolejny ≥ %.1f%% niżej, koniec %d świece H4 po dołku H4%n",
                c.contextBelow(), c.windowBelow(), c.minDropPct(), c.contextBarsAfterTrough()));
        s.append(String.format(Locale.ROOT, "cykle    %d, w tym %d bez zakupu; zakupów %d%n",
                cycles.size(), empty, r.buys().size()));
        s.append(String.format(Locale.ROOT, "%-4s %-16s %-16s %6s %6s %5s %10s %10s %10s%n",
                "#", "start (Warszawa)", "koniec", "H4 min", "dni", "zak.", "1. zakup", "średnia", "dno cyklu"));
        for (Cycle x : cycles) {
            double days = x.end() == null ? Double.NaN
                    : Duration.between(x.start(), x.end()).toHours() / 24.0;
            s.append(String.format(Locale.ROOT, "%-4d %-16s %-16s %6.1f %6.1f %5d %10s %10s %10s%n",
                    x.number(), WARSAW.format(x.start()), x.end() == null ? "(trwa)" : WARSAW.format(x.end()),
                    x.lowestContextWt1(), days, x.buys().size(),
                    x.buys().isEmpty() ? "-" : fmt(x.buys().getFirst().price()),
                    x.buys().isEmpty() ? "-" : fmt(x.avgPrice()), fmt(x.low())));
        }
        log.info(s.toString());
    }

    private static void writeBuys(Path out, Result r) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("cycle,number,close_utc,close_warsaw,price,h4_wt1,h1_wt1,m5_wt1");
        for (Buy b : r.buys()) {
            lines.add(String.format(Locale.ROOT, "%d,%d,%s,%s,%s,%.1f,%.1f,%.1f", b.cycle(), b.number(),
                    b.time().toInstant(), WARSAW.format(b.time()), fmt(b.price()), b.contextWt1(), b.windowWt1(), b.entryWt1()));
        }
        Files.write(out, lines);
        log.info("Buys written to {}", out);
    }

    private static String fmt(double price) {
        return Double.isNaN(price) ? "-" : String.format(Locale.ROOT, price >= 100 ? "%.2f" : "%.4f", price);
    }
}
