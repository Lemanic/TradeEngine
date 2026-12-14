package pl.tradeengine.backtest;

import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Result;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.export.AccumulationPineExporter;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Layers;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Marker;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Side;
import pl.tradeengine.backtest.export.AccumulationPineExporter.Track;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Pine of the H4-divergence variant ({@code docs/momentum-accumulation-research.md} 3.25) on CRYPTO:BTCUSD M5 from
 * 2022-04: the dry run's buys (H4 &gt; M15 &gt; M5 −60/−50) and sells (D1 &gt; M15 &gt; M5 +40/+40), the buys that the
 * variant doubles (within 12 H4 candles after a bullish H4 divergence whose second trough is below −60) as an
 * orange "×2" diamond, and every bullish H4 divergence where it was confirmed.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDivergencePineExport</pre>
 */
public class AccumulationDivergencePineExport {

    public static void main(String[] args) throws Exception {
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m15 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(15));
        List<Bar> h4 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(4));
        List<Bar> d1 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofDays(1));

        Config buy = AccumulationFilterBacktest.BASE;
        Result bought = new MomentumAccumulationSimulator(buy).run(e, m15, h4);
        Config sell = new Config(-40, -40, 1, 3);
        Result sold = SignalMirror.result(new MomentumAccumulationSimulator(sell)
                .run(SignalMirror.bars(e), SignalMirror.bars(m15), SignalMirror.bars(d1)));

        List<AccumulationDivergenceBacktest.Div> all = AccumulationDivergenceBacktest.divergences(h4);
        List<AccumulationDivergenceBacktest.Div> deep = all.stream().filter(d -> d.osc() < -60).toList();
        List<AccumulationZoneFilterBacktest.Alert> buyAlerts = bought.buys().stream()
                .map(b -> new AccumulationZoneFilterBacktest.Alert(b.time().toInstant(), true, b.price())).toList();
        Set<Instant> doubled = AccumulationDivergenceBacktest.boosted(buyAlerts, deep, 12);

        List<String[]> rows = List.of(
                new String[]{"Wariant", "zakup ×2 do 12 świec H4 po dywergencji byczej H4 z 2. dołkiem < -60 (docs 3.25)"},
                new String[]{"Zakupy ×2", doubled.size() + " z " + bought.buys().size()},
                new String[]{"Wynik", "bez przewagi: sygnały -0.1…-0.8 pp, plan ze strefą +0.003 kapitał/hold"},
                new String[]{"Dywergencje", "fiolet D = każda bycza H4, potwierdzona świecę po dołku"});
        Path out = Path.of("output/btc_accumulation_h4_divergence.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers("H4", "M15", "M5"), doubled, "×2"),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers("D1", "M15", "M5"))),
                "BTC akumulacja: zakup ×2 po dywergencji H4", rows,
                List.of(new Marker("Dywergencja bycza H4", all.stream().map(AccumulationDivergenceBacktest.Div::confirmed).toList(),
                        "shape.triangleup", "location.bottom", "color.purple", "D")),
                out);
        System.out.printf("%s: %d zakupów (×2: %d), %d sprzedaży, %d dywergencji (%d z 2. dołkiem < -60)%n", out,
                bought.buys().size(), doubled.size(), sold.buys().size(), all.size(), deep.size());
    }
}
