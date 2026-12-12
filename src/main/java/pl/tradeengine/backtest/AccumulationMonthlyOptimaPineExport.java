package pl.tradeengine.backtest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Layers;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Track;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Pine of the monthly optima ({@code docs/momentum-accumulation-research.md} 3.22): in every month of the bull market
 * the signals of that month's best thresholds, chosen <b>after the fact</b> by
 * {@link AccumulationMonthlyOptimaBacktest} (reads {@code output/btc_monthly_optima.json}, run that first). A cycle
 * belongs to the month it starts in. To be laid over {@code output/btc_best_h8_m10_m5_sell_h12_m10_m5.pine}, the fixed
 * thresholds, to see what the hindsight changes.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationMonthlyOptimaPineExport</pre>
 */
public class AccumulationMonthlyOptimaPineExport {

    public static void main(String[] args) throws Exception {
        JsonNode months = new ObjectMapper().readTree(Path.of("output/btc_monthly_optima.json").toFile()).get("months");
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h8 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(8));
        List<Bar> h12 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(12));
        List<Bar> me = SignalMirror.bars(e);
        List<Bar> mw = SignalMirror.bars(m10);
        List<Bar> mc = SignalMirror.bars(h12);

        Map<String, List<Cycle>> buyRuns = new HashMap<>();
        Map<String, List<Cycle>> sellRuns = new HashMap<>();
        Function<double[], List<Cycle>> buyRun = t -> buyRuns.computeIfAbsent(t[0] + "/" + t[1],
                k -> new MomentumAccumulationSimulator(new Config(t[0], t[1], 1, 3)).run(e, m10, h8).cycles());
        Function<double[], List<Cycle>> sellRun = t -> sellRuns.computeIfAbsent(t[0] + "/" + t[1],
                k -> SignalMirror.result(new MomentumAccumulationSimulator(new Config(-t[0], -t[1], 1, 3)).run(me, mw, mc)).cycles());

        List<Cycle> buys = new ArrayList<>();
        List<Cycle> sells = new ArrayList<>();
        List<String> perMonth = new ArrayList<>();
        for (JsonNode m : months) {
            YearMonth ym = YearMonth.parse(m.get("m").asText());
            String b = "—";
            String s = "—";
            if (!m.get("bC").isNull()) {
                double[] t = {m.get("bC").asDouble(), m.get("bW").asDouble()};
                pick(buyRun.apply(t), ym, buys);
                b = String.format(Locale.ROOT, "%.0f/%.0f", t[0], t[1]);
            }
            if (!m.get("sC").isNull()) {
                double[] t = {m.get("sC").asDouble(), m.get("sW").asDouble()};
                pick(sellRun.apply(t), ym, sells);
                s = String.format(Locale.ROOT, "+%.0f/+%.0f", t[0], t[1]);
            }
            perMonth.add(ym + " " + b + " " + s);
        }

        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"Uwaga", "progi najlepsze PO FAKCIE w każdym miesiącu (docs 3.22) — nie do handlu, do porównania ze stałymi"});
        rows.add(new String[]{"Stałe progi", "zakup H8>M10>M5 −50/−50, sprzedaż H12>M10>M5 +50/+40 (btc_best_h8_m10_m5_sell_h12_m10_m5.pine)"});
        for (int i = 0; i < perMonth.size(); i += 4) {
            rows.add(new String[]{i == 0 ? "Miesiąc zakup sprzedaż" : "", String.join(" · ", perMonth.subList(i, Math.min(i + 4, perMonth.size())))});
        }
        Path out = Path.of("output/btc_monthly_optima_h8_m10_m5_sell_h12_m10_m5.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, buys, new Config(-50, -50, 1, 3), new Layers("H8", "M10", "M5")),
                        new Track(Side.SELL, sells, new Config(-50, -40, 1, 3), new Layers("H12", "M10", "M5"))),
                "BTC optima miesięczne (po fakcie) H8/H12>M10>M5", rows, out);
        System.out.printf("%s: %d cykli zakupu, %d zakupów; %d cykli sprzedaży, %d sprzedaży; %d wariantów zakupu, %d sprzedaży%n", out,
                buys.size(), buys.stream().mapToInt(c -> c.buys().size()).sum(),
                sells.size(), sells.stream().mapToInt(c -> c.buys().size()).sum(), buyRuns.size(), sellRuns.size());
    }

    /** Cycles of one run that start in the month, renumbered after the ones already picked. */
    static void pick(List<Cycle> run, YearMonth ym, List<Cycle> into) {
        for (Cycle c : run) {
            if (!YearMonth.from(c.start().withZoneSameInstant(ZoneOffset.UTC)).equals(ym)) {
                continue;
            }
            int n = into.size() + 1;
            List<Buy> buys = c.buys().stream().map(b -> new Buy(n, b.number(), b.barOpen(), b.time(), b.price(), b.low(),
                    b.contextWt1(), b.windowWt1(), b.entryWt1())).toList();
            into.add(new Cycle(n, c.start(), c.contextTrough(), c.end(), c.startContextWt1(), c.lowestContextWt1(),
                    c.high(), c.low(), buys));
        }
    }
}
