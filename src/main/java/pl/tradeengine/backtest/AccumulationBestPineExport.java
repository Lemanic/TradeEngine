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
import java.time.Duration;
import java.util.List;

/**
 * Pine of the best buy rule of the timeframe grid ({@code docs/momentum-accumulation-research.md} 3.15),
 * H8 &gt; M10 &gt; M5 −50/−50, with the sell signals D1 &gt; M15 &gt; M5 +40/+40, on CRYPTO:BTCUSD M5 from 2022-04.
 * M10 and H8 are built from M5 like in the grid (M10 is not an app timeframe).
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationBestPineExport</pre>
 */
public class AccumulationBestPineExport {

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h8 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(8));
        List<Bar> m15 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(15));
        List<Bar> d1 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofDays(1));

        Config buy = new Config(-50, -50, 1, 3);
        Result bought = new MomentumAccumulationSimulator(buy).run(e, m10, h8);
        Config sell = new Config(-40, -40, 1, 3);
        Result sold = SignalMirror.result(new MomentumAccumulationSimulator(sell)
                .run(SignalMirror.bars(e), SignalMirror.bars(m15), SignalMirror.bars(d1)));

        List<String[]> rows = List.of(
                new String[]{"Strategia", "kandydat z siatki interwałów (docs 3.15); wersja na sucho nadal H4>M15>M5 -60/-50"},
                new String[]{"Nad losowymi, hossa 2022-07–2025-10", "+5.32 pp (średnio 9 progów +4.59; obecna H4>M15>M5 +3.92)"},
                new String[]{"Binance 2018-19 / 2020-21 / 2022 I-VI", "+5.38 / +5.14 / +3.02 pp (średnio 9 progów)"},
                new String[]{"Sprzedaż", "sygnały szczytów D1>M15>M5; w wersji na sucho tylko spłata pożyczki"});
        Path out = Path.of("output/btc_best_h8_m10_m5.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers("H8", "M10", "M5")),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers("D1", "M15", "M5"))),
                "BTC akumulacja H8>M10>M5 (kandydat)", rows, out);
        System.out.printf("%s: %d cykli zakupu, %d zakupów; %d cykli sprzedaży, %d sprzedaży%n", out,
                bought.cycles().size(), bought.buys().size(), sold.cycles().size(), sold.buys().size());
    }
}
