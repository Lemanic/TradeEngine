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
 * Pine of the signals the production dry run trades on: buy H4 &gt; M15 &gt; M5 −60/−50, sell D1 &gt; M15 &gt; M5
 * +40/+40, on CRYPTO:BTCUSD M5 from 2022-04 — signals only, the account (floor budget) is not drawn.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDryRunPineExport</pre>
 */
public class AccumulationDryRunPineExport {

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

        List<String[]> rows = List.<String[]>of(new String[]{"Strategia", "wersja na sucho na prodzie (od 2026-12-12): sygnały, bez konta"});
        Path out = Path.of("output/btc_dry_run_buy_h4_m15_m5_sell_d1_m15_m5.pine");
        new AccumulationPineExporter().export(List.of(
                        new Track(Side.BUY, bought.cycles(), buy, new Layers("H4", "M15", "M5")),
                        new Track(Side.SELL, sold.cycles(), sell, new Layers("D1", "M15", "M5"))),
                "BTC na sucho: zakup H4>M15>M5, sprzedaż D1>M15>M5", rows, out);
        System.out.printf("%s: %d cykli zakupu, %d zakupów; %d cykli sprzedaży, %d sprzedaży; ostatnia świeca %s%n", out,
                bought.cycles().size(), bought.buys().size(), sold.cycles().size(), sold.buys().size(), m5.getLast().closeTime());
    }
}
