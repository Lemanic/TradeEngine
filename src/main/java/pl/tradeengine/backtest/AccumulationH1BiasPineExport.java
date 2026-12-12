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
 * Pine of the best H1-context setting ({@code docs/momentum-accumulation-research.md} 3.24): buying H1 &gt; M10 &gt; M5
 * −50/−50 without spacing, selling H1 &gt; M10 &gt; M5 +60/+70 with 1% spacing, on CRYPTO:BTCUSD M5 from 2022-04.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationH1BiasPineExport</pre>
 */
public class AccumulationH1BiasPineExport {

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h1 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(1));

        Config buy = new Config(-50, -50, 0, 3);
        Result bought = new MomentumAccumulationSimulator(buy).run(e, m10, h1);
        Config sell = new Config(-60, -70, 1, 3);
        Result sold = SignalMirror.result(new MomentumAccumulationSimulator(sell)
                .run(SignalMirror.bars(e), SignalMirror.bars(m10), SignalMirror.bars(h1)));

        List<String[]> rows = List.of(
                new String[]{"Ustawienie", "najlepsze z biasem H1 (docs 3.24); wersja na sucho nadal H4>M15>M5 / D1>M15>M5"},
                new String[]{"Zakup", "~22/mies.; nad losowymi IS 2023-24 +1.81 pp, OOS 2025-26 +1.46 pp; bez odstępu"},
                new String[]{"Sprzedaż", "~9/mies.; nad losowymi IS +1.79 pp, OOS +2.19 pp; odstęp 1%"},
                new String[]{"Dla porównania", "swing H4>M15>M5: ~5 zakupów/mies., OOS +2.04 pp"});
        Path out = Path.of("output/btc_h1_bias_buy_h1_m10_m5_sell_h1_m10_m5.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers("H1", "M10", "M5")),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers("H1", "M10", "M5"))),
                "BTC bias H1: zakup H1>M10>M5 -50/-50, sprzedaż +60/+70", rows, out);
        System.out.printf("%s: %d cykli zakupu, %d zakupów; %d cykli sprzedaży, %d sprzedaży%n", out,
                bought.cycles().size(), bought.buys().size(), sold.cycles().size(), sold.buys().size());
    }
}
