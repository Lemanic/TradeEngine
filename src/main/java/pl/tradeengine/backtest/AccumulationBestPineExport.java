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
 * Pine of the best pair of the timeframe grids ({@code docs/momentum-accumulation-research.md} 3.15–3.16):
 * buying H8 &gt; M10 &gt; M5 −50/−50, selling H12 &gt; M10 &gt; M5 +50/+40, on CRYPTO:BTCUSD M5 from 2022-04.
 * M10, H8 and H12 are built from M5 like in the grid (M10 is not an app timeframe).
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationBestPineExport</pre>
 */
public class AccumulationBestPineExport {

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h8 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(8));
        List<Bar> h12 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(12));

        Config buy = new Config(-50, -50, 1, 3);
        Result bought = new MomentumAccumulationSimulator(buy).run(e, m10, h8);
        Config sell = new Config(-50, -40, 1, 3);
        Result sold = SignalMirror.result(new MomentumAccumulationSimulator(sell)
                .run(SignalMirror.bars(e), SignalMirror.bars(m10), SignalMirror.bars(h12)));

        List<String[]> rows = List.of(
                new String[]{"Para", "kandydat z siatek interwałów (docs 3.15-3.16); wersja na sucho nadal H4>M15>M5 / D1>M15>M5"},
                new String[]{"Zakup: hossa 2022-07–2025-10", "+5.32 pp nad losowymi (średnio 9 progów +4.59; obecny H4>M15>M5 +3.92)"},
                new String[]{"Zakup: Binance 2018-19 / 2020-21 / 2022", "+5.38 / +5.14 / +3.02 pp (średnio 9 progów)"},
                new String[]{"Sprzedaż: hossa 2022-07–2025-10", "+3.72 pp nad losowymi (średnio 9 progów; obecna D1>M15>M5 +3.24)"},
                new String[]{"Sprzedaż: Binance 2018-19 / 2020-21 / 2022", "+8.78 / +4.95 / +3.35 pp; w planie ze strefą sprzedaż tylko spłaca pożyczkę"});
        Path out = Path.of("output/btc_best_h8_m10_m5_sell_h12_m10_m5.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers("H8", "M10", "M5")),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers("H12", "M10", "M5"))),
                "BTC zakup H8>M10>M5, sprzedaż H12>M10>M5", rows, out);
        System.out.printf("%s: %d cykli zakupu, %d zakupów; %d cykli sprzedaży, %d sprzedaży%n", out,
                bought.cycles().size(), bought.buys().size(), sold.cycles().size(), sold.buys().size());
    }
}
