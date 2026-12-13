package pl.tradeengine.backtest;

import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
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
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Pine of any buy/sell pair on any M5 file — e.g. the TAO winners of part 3.27. Arguments:
 * {@code <m5.csv> <symbol> <buy C>W>E> <buy context level> <buy window level> <sell C>W>E> <sell context level>
 * <sell window level> <out.pine> [simFrom yyyy-mm-dd] [label=value …]}; levels as distances from zero (50 = −50 when
 * buying, +50 when selling). Intervals of any duration are built from M5 like the timeframe grid.
 *
 * <pre>./mvnw -q exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationPairPineExport -Dexec.args="data/tao_m5.csv TAOBUSD H4>M15>M5 60 50 D1>M15>M5 40 40 output/tao.pine 2023-11-01"</pre>
 */
public class AccumulationPairPineExport {

    public static void main(String[] args) throws Exception {
        if (args.length >= 10) {
            AccumulationTimeframeGridBacktest.SIM_FROM = java.time.LocalDate.parse(args[9]).atStartOfDay(ZoneOffset.UTC);
        }
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of(args[0]), new Symbol(args[1]), Timeframe.M5);
        String[] b = args[2].split(">");
        String[] s = args[5].split(">");
        Config buy = new Config(-Double.parseDouble(args[3]), -Double.parseDouble(args[4]), 1, 3);
        Config sell = new Config(-Double.parseDouble(args[6]), -Double.parseDouble(args[7]), 1, 3);
        Result bought = new MomentumAccumulationSimulator(buy).run(bars(m5, b[2]), bars(m5, b[1]), bars(m5, b[0]));
        Result sold = SignalMirror.result(new MomentumAccumulationSimulator(sell).run(SignalMirror.bars(bars(m5, s[2])),
                SignalMirror.bars(bars(m5, s[1])), SignalMirror.bars(bars(m5, s[0]))));
        List<String[]> rows = new ArrayList<>();
        for (int i = 10; i < args.length; i++) {
            String[] kv = args[i].split("=", 2);
            rows.add(new String[]{kv[0].replace('_', ' '), kv.length > 1 ? kv[1].replace('_', ' ') : ""});
        }
        Path out = Path.of(args[8]);
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers(b[0], b[1], b[2])),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers(s[0], s[1], s[2]))),
                args[1] + " zakup " + args[2] + ", sprzedaż " + args[5], rows, out);
        System.out.printf("%s: %d zakupów w %d cyklach, %d sprzedaży w %d cyklach, od %s%n", out, bought.buys().size(),
                bought.cycles().size(), sold.buys().size(), sold.cycles().size(), AccumulationTimeframeGridBacktest.SIM_FROM);
    }

    private static List<Bar> bars(List<PriceCandle> m5, String tf) {
        return AccumulationTimeframeGridBacktest.bars(m5, AccumulationTimeframeGridBacktest.TF.get(tf));
    }
}
