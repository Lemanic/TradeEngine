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
 * The live dry run ({@link AccumulationDryRunService}, the code prod runs) replayed over all BTC M5 history: how big
 * the buys and sales get (in USD and % of equity), which start capital keeps every trade above Hyperliquid's 10 USD
 * minimum, how large the core grows against the capital, and a sample of the Telegram messages.
 * Results are written down in {@code docs/momentum-accumulation-research.md}.
 *
 * <pre>./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDryRunReplay [-Dexec.args="2022-10-01T00:00:00Z 500"]</pre>
 */
public class AccumulationDryRunReplay {
    static Instant now;

    public static void main(String[] args) throws Exception {
        double capital = args.length > 1 ? Double.parseDouble(args[1]) : 500;
        Symbol btc = new Symbol("BTCUSD");
        List<PriceCandle> m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), btc, Timeframe.M5);
        List<Timeframe> tfs = List.of(Timeframe.M5, Timeframe.M15, Timeframe.H4, Timeframe.D1);
        Map<Timeframe, List<Candle>> candles = new EnumMap<>(Timeframe.class);
        candles.put(Timeframe.M5, m5.stream().map(AccumulationDryRunReplay::candle).toList());
        for (Timeframe tf : tfs.subList(1, 4)) {
            candles.put(tf, CandleResampler.resample(m5, tf).stream().map(AccumulationDryRunReplay::candle).toList());
        }
        Settings settings = new Settings(btc,
                new Side(Timeframe.H4, Timeframe.M15, Timeframe.M5, new AccumulationRule.Config(-60, -50, 1, 3)),
                new Side(Timeframe.D1, Timeframe.M15, Timeframe.M5, new AccumulationRule.Config(-40, -40, 1, 3)),
                new AccumulationLedger.Settings(capital, 0.20, 2.0, 0.50), Duration.ofMinutes(15));
        List<AccumulationTrade> trades = new ArrayList<>();
        AccumulationLedgerStore store = new AccumulationLedgerStore() {
            Optional<AccumulationLedger.State> s = Optional.empty();
            public Optional<AccumulationLedger.State> load() { return s; }
            public void save(AccumulationLedger.State st) { s = Optional.of(st); }
        };
        AccumulationTradeRepository repo = new AccumulationTradeRepository() {
            public AccumulationTrade save(AccumulationTrade t) { trades.add(t); return t; }
            public List<AccumulationTrade> findBySymbol(String s) { return trades; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        List<String> msgs = new ArrayList<>();
        Instant start = Instant.parse(args.length > 0 ? args[0] : "2022-10-01T00:00:00Z");
        now = start;
        AccumulationDryRunService service = new AccumulationDryRunService(settings, store, repo, msgs::add, clock);
        for (Timeframe tf : tfs) {
            service.warmUp(btc, tf, candles.get(tf).stream().filter(c -> !c.closeTime().isAfter(start)).toList());
        }
        List<Candle> live = new ArrayList<>();
        tfs.forEach(tf -> candles.get(tf).stream().filter(c -> c.closeTime().isAfter(start)).forEach(live::add));
        live.sort(Comparator.comparing(Candle::closeTime).thenComparing(c -> c.timeframe().getDuration()));
        for (Candle c : live) {
            now = c.closeTime().plusSeconds(10);
            service.onClosed(c);
        }

        System.out.printf("od %s do %s, start %.0f USD%n", start, live.getLast().closeTime(), capital);
        for (AccumulationTrade.Side side : AccumulationTrade.Side.values()) {
            List<AccumulationTrade> done = trades.stream().filter(t -> t.side() == side && t.executed()).toList();
            long skipped = trades.stream().filter(t -> t.side() == side && !t.executed()).count();
            double[] usd = done.stream().mapToDouble(t -> t.usd().doubleValue()).sorted().toArray();
            double[] ofEq = done.stream().mapToDouble(t -> t.usd().doubleValue()
                    / (t.equityAfter().doubleValue())).sorted().toArray();
            System.out.printf("%n%s: wykonane %d, pominięte %d%n", side, usd.length, skipped);
            System.out.printf("  USD  min %.2f · p5 %.2f · p10 %.2f · p25 %.2f · mediana %.2f · max %.2f%n",
                    usd[0], p(usd, 5), p(usd, 10), p(usd, 25), p(usd, 50), usd[usd.length - 1]);
            System.out.printf("  %% kapitału (equity po transakcji)  min %.2f%% · p5 %.2f%% · p10 %.2f%% · mediana %.2f%% · max %.2f%%%n",
                    100 * ofEq[0], 100 * p(ofEq, 5), 100 * p(ofEq, 10), 100 * p(ofEq, 50), 100 * ofEq[ofEq.length - 1]);
            for (double limit : new double[]{10, 20, 50}) {
                System.out.printf("  poniżej %.0f USD: %d%n", limit, Arrays.stream(usd).filter(v -> v < limit).count());
            }
            System.out.println("  5 najmniejszych:");
            done.stream().sorted(Comparator.comparing(t -> t.usd().doubleValue())).limit(5).forEach(t ->
                    System.out.printf("    %s  %.2f USD  kapitał %.2f  lewar po %.2fx  cykl %d nr %d%n", t.signalTime(),
                            t.usd().doubleValue(), t.equityAfter().doubleValue(), t.exposureAfter(), t.cycle(), t.number()));
        }
        System.out.println();
        // Every rule is a percentage, so all amounts scale linearly with the start capital.
        long buys = trades.stream().filter(t -> t.executed() && t.side() == AccumulationTrade.Side.BUY).count();
        long sells = trades.stream().filter(t -> t.executed() && t.side() == AccumulationTrade.Side.SELL).count();
        for (double cap : new double[]{100, 150, 200, 300, 400, 500, 1000}) {
            double k = cap / capital;
            long b = trades.stream().filter(t -> t.executed() && t.side() == AccumulationTrade.Side.BUY && t.usd().doubleValue() * k < 10).count();
            long sl = trades.stream().filter(t -> t.executed() && t.side() == AccumulationTrade.Side.SELL && t.usd().doubleValue() * k < 10).count();
            double minEq = trades.stream().mapToDouble(t -> t.equityAfter().doubleValue()).min().orElse(0) * k;
            System.out.printf("start %.0f USD: zakupów < 10 USD %d z %d, sprzedaży < 10 USD %d z %d, najniższy kapitał %.0f USD%n",
                    cap, b, buys, sl, sells, minEq);
        }
        AccumulationTrade last = trades.getLast();
        for (String key : List.of("KUP (na sucho)", "pominięty:", "SPRZEDAJ (na sucho)", "bez sprzedaży:", "strefa zakupu otwarta", "strefa zakupu zamknięta", "strefa sprzedaży otwarta")) {
            msgs.stream().filter(m -> m.contains(key) && (!key.startsWith("KUP") || !m.contains("pominięty")) && (!key.startsWith("SPRZEDAJ") || !m.contains("bez sprzedaży")))
                    .skip(key.startsWith("KUP") ? 40 : 3).findFirst().ifPresent(m -> System.out.println("=====\n" + m));
        }
        System.out.println("\n--- core jako % kapitału (po każdej transakcji) ---");
        double[] corePct = trades.stream().filter(AccumulationTrade::executed).mapToDouble(t ->
                100 * t.coreBtcAfter().doubleValue() * t.price().doubleValue() / t.equityAfter().doubleValue()).sorted().toArray();
        System.out.printf("min %.0f%% · p25 %.0f%% · mediana %.0f%% · p75 %.0f%% · p90 %.0f%% · max %.0f%%%n",
                corePct[0], p(corePct, 25), p(corePct, 50), p(corePct, 75), p(corePct, 90), corePct[corePct.length - 1]);
        trades.stream().filter(AccumulationTrade::executed)
                .collect(java.util.stream.Collectors.groupingBy(t -> t.signalTime().toString().substring(0, 4), TreeMap::new,
                        java.util.stream.Collectors.toList()))
                .forEach((y, l) -> { AccumulationTrade t = l.getLast();
                    System.out.printf("%s koniec: kapitał %.0f · core %.4f BTC = %.0f USD (%.0f%% kapitału) · lewar %.2fx%n", y,
                            t.equityAfter().doubleValue(), t.coreBtcAfter().doubleValue(),
                            t.coreBtcAfter().doubleValue() * t.price().doubleValue(),
                            100 * t.coreBtcAfter().doubleValue() * t.price().doubleValue() / t.equityAfter().doubleValue(), t.exposureAfter()); });
        System.out.printf("%nkapitał na końcu ~%.0f USD%n", last.equityAfter().doubleValue());
    }

    static double p(double[] sorted, double pct) {
        return sorted[(int) Math.min(sorted.length - 1, Math.floor(pct / 100 * sorted.length))];
    }

    static Candle candle(PriceCandle p) {
        return new Candle(new Symbol("BTCUSD"), p.timeframe(), p.openTime().toInstant(), p.open(), p.high(), p.low(),
                p.close(), BigDecimal.ZERO);
    }
}
