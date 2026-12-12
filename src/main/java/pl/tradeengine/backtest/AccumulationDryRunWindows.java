package pl.tradeengine.backtest;

import pl.tradeengine.application.service.accumulation.AccumulationDryRunService;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Settings;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService.Side;
import pl.tradeengine.backtest.accumulation.CandleResampler;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.accumulation.AccumulationLedgerStore;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;

/**
 * The live dry run ({@link AccumulationDryRunService}) started every quarter from 2022-10 and run for 2 and 3 years from
 * 500 USD: end capital against holding BTC, the deepest drawdown, the highest leverage, the core against the capital, and
 * the funding the run would have paid. Results in {@code docs/momentum-accumulation-research.md}.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDryRunWindows</pre>
 *
 * Marked daily at the D1 close; liquidation checked at the D1 low with a 1.25% maintenance margin (BTC on Hyperliquid, max 40x).
 * Funding is only estimated next to the result (0.01% per 8 h on the whole position), not taken from the capital; no fees.
 */
public class AccumulationDryRunWindows {
    static Instant now;
    static final double MM = 0.0125;
    static final double FUNDING_APR = 0.1095;   // 0.01% / 8h, the usual base rate, on the whole notional

    public static void main(String[] args) throws Exception {
        Symbol btc = new Symbol("BTCUSD");
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), btc, Timeframe.M5);
        List<Timeframe> tfs = List.of(Timeframe.M5, Timeframe.M15, Timeframe.H4, Timeframe.D1);
        Map<Timeframe, List<Candle>> candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5.stream().map(AccumulationDryRunWindows::candle).toList());
        for (Timeframe tf : tfs.subList(1, 4)) {
            candles.put(tf, CandleResampler.resample(m5, tf).stream().map(AccumulationDryRunWindows::candle).toList());
        }
        Instant dataEnd = candles.get(Timeframe.D1).getLast().closeTime();
        System.out.println("start       lata | kapitał końc. | BTC hold | max obsunięcie | max lewar | core/kapitał koniec | likwidacja | funding ~11%/r");
        for (int years : new int[]{2, 3}) {
            for (LocalDate d = LocalDate.of(2022, 10, 1); ; d = d.plusMonths(3)) {
                Instant start = d.atStartOfDay(ZoneOffset.UTC).toInstant();
                Instant end = d.plusYears(years).atStartOfDay(ZoneOffset.UTC).toInstant();
                if (end.isAfter(dataEnd)) {
                    break;
                }
                run(btc, tfs, candles, start, end, years);
            }
            System.out.println();
        }
    }

    static void run(Symbol btc, List<Timeframe> tfs, Map<Timeframe, List<Candle>> candles, Instant start, Instant end, int years) {
        Settings settings = new Settings(btc,
                new Side(Timeframe.H4, Timeframe.M15, Timeframe.M5, new AccumulationRule.Config(-60, -50, 1, 3)),
                new Side(Timeframe.D1, Timeframe.M15, Timeframe.M5, new AccumulationRule.Config(-40, -40, 1, 3)),
                new AccumulationLedger.Settings(500, 0.20, 2.0, 0.50), Duration.ofMinutes(15));
        AccumulationLedgerStore store = new AccumulationLedgerStore() {
            Optional<AccumulationLedger.State> s = Optional.empty();
            public Optional<AccumulationLedger.State> load() { return s; }
            public void save(AccumulationLedger.State st) { s = Optional.of(st); }
        };
        AccumulationTradeRepository repo = new AccumulationTradeRepository() {
            public AccumulationTrade save(AccumulationTrade t) { return t; }
            public List<AccumulationTrade> findBySymbol(String s) { return List.of(); }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        now = start;
        AccumulationDryRunService service = new AccumulationDryRunService(settings, store, repo, s -> {}, clock);
        for (Timeframe tf : tfs) {
            service.warmUp(btc, tf, candles.get(tf).stream().filter(c -> !c.closeTime().isAfter(start)).toList());
        }
        List<Candle> live = new ArrayList<>();
        tfs.forEach(tf -> candles.get(tf).stream().filter(c -> c.closeTime().isAfter(start) && !c.closeTime().isAfter(end)).forEach(live::add));
        live.sort(Comparator.comparing(Candle::closeTime).thenComparing(c -> c.timeframe().getDuration()));
        double peak = 500, maxDd = 0, maxLev = 0, funding = 0;
        String liquidated = "nie";
        double firstPrice = Double.NaN, lastPrice = Double.NaN;
        AccumulationLedger.Snapshot last = null;
        for (Candle c : live) {
            now = c.closeTime().plusSeconds(10);
            service.onClosed(c);
            if (c.timeframe() != Timeframe.D1) {
                continue;
            }
            AccumulationLedger ledger = service.ledger().orElseThrow();
            if (Double.isNaN(firstPrice)) {
                firstPrice = c.open().doubleValue();
            }
            lastPrice = c.close().doubleValue();
            AccumulationLedger.State st = ledger.state();
            double atLow = st.cash() + st.btc() * c.low().doubleValue();
            if (liquidated.equals("nie") && st.btc() > 0 && atLow <= MM * st.btc() * c.low().doubleValue()) {
                liquidated = c.openTime().toString().substring(0, 10);
            }
            AccumulationLedger.Snapshot s = ledger.snapshot(lastPrice);
            funding += s.positionUsd() * FUNDING_APR / 365;
            peak = Math.max(peak, s.equity());
            maxDd = Math.max(maxDd, 1 - Math.min(atLow, s.equity()) / peak);
            maxLev = Math.max(maxLev, s.exposure());
            last = s;
        }
        double hold = 500 * lastPrice / firstPrice;
        System.out.printf("%s  %d   | %8.0f USD  | %5.0f USD |     %5.1f%%     |   %4.2fx   |       %4.0f%%        | %-10s | -%.0f USD%n",
                start.toString().substring(0, 10), years, last.equity(), hold, 100 * maxDd, maxLev,
                100 * last.coreBtc() * lastPrice / last.equity(), liquidated, funding);
    }

    static Candle candle(PriceCandle p) {
        return new Candle(new Symbol("BTCUSD"), p.timeframe(), p.openTime().toInstant(), p.open(), p.high(), p.low(),
                p.close(), BigDecimal.ZERO);
    }
}
