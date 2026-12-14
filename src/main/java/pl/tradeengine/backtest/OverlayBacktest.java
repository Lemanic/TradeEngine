package pl.tradeengine.backtest;

import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Alert;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * HODL plus a leveraged overlay ({@code docs/momentum-accumulation-research.md} 3.29): the whole capital is bought on
 * day one and never sold (the core — exactly HODL); on every buy signal the account borrows {@code packet} × equity
 * more, up to {@code cap} × equity of position; on a sell signal it sells just enough to repay the loan. What the
 * overlay bought cheaper than it sold stays as extra coins. Optionally a stop on the overlay: when the price falls
 * {@code stop} below the overlay's average buy price, the loan is repaid there; and a take profit ({@code -Dexec.args=tp}):
 * when the price rises {@code tp} above that average, the loan is repaid there, before any sell signal.
 *
 * <p>Costs: funding (10.95%/year) on the borrowed part, hourly. Walked on H1: stops and take profits only on hours
 * after the last buy. Liquidation at the hour's low when equity falls under
 * the maintenance margin of the whole position (BTC 1.25%, TAO 10% — Hyperliquid's 40x and 5x), the account is then
 * zero. BTC on Binance (2018–2026), 18-month windows every 3 months, the dry run's pair (H4/D1 &gt; M15 &gt; M5) and the
 * H8 pair; TAO on CRYPTO:TAOBUSD, 12-month windows every month, the pair of part 3.27.
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.OverlayBacktest</pre>
 */
public class OverlayBacktest {

    static final double CAPITAL = 1000;
    static final double APR = 0.1095;

    record Variant(String name, double cap, double packet, double stop, double tp) {}

    record Market(String name, List<Bar> d1, List<Bar> path, List<Alert> alerts, double maintenance, List<Instant[]> windows) {}

    record Outcome(double equity, double units, double holdEquity, double holdUnits, boolean liquidated, double closest,
                   double funding, double maxDd, int buys, int repays, int stops) {}

    public static void main(String[] args) throws Exception {
        AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2017, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        List<PriceCandle> btc = new HistoricalCandleLoader().loadFromCsv(Path.of("data/binance/btcusdt_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> b = new HashMap<>();
        Function<String, List<Bar>> bt = n -> b.computeIfAbsent(n, k -> AccumulationTimeframeGridBacktest.bars(btc, AccumulationTimeframeGridBacktest.TF.get(k)));
        List<Instant[]> btcWindows = windows(LocalDate.of(2018, 4, 1), LocalDate.of(2026, 11, 1), 18, 3);
        List<Market> markets = new ArrayList<>();
        markets.add(new Market("BTC, para H4/D1>M15>M5 (na sucho)", bt.apply("D1"), bt.apply("H1"),
                alerts(bt, "H4", "M15", -60, -50, "D1", "M15", -40, -40), 0.0125, btcWindows));
        markets.add(new Market("BTC, para H8/H12>M10>M5", bt.apply("D1"), bt.apply("H1"),
                alerts(bt, "H8", "M10", -50, -50, "H12", "M10", -50, -40), 0.0125, btcWindows));

        AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2023, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        List<PriceCandle> tao = new HistoricalCandleLoader().loadFromCsv(Path.of("data/tao_m5.csv"), new Symbol("TAOBUSD"), Timeframe.M5);
        Map<String, List<Bar>> t = new HashMap<>();
        Function<String, List<Bar>> tt = n -> t.computeIfAbsent(n, k -> AccumulationTimeframeGridBacktest.bars(tao, AccumulationTimeframeGridBacktest.TF.get(k)));
        markets.add(new Market("TAO, para H8>M10>M5 / D2>M10>M5", tt.apply("D1"), tt.apply("H1"),
                alerts(tt, "H8", "M10", -60, -50, "D2", "M10", -30, -40), 0.10,
                windows(LocalDate.of(2023, 11, 1), LocalDate.of(2026, 12, 1), 12, 1)));

        List<Variant> variants = new ArrayList<>();
        boolean tps = Arrays.asList(args).contains("tp");
        for (double cap : tps ? new double[]{1.25, 1.5} : new double[]{1.25, 1.5, 2.0}) {
            for (double packet : tps ? new double[]{0.25} : new double[]{0.10, 0.25}) {
                for (double stop : new double[]{0, 0.20}) {
                    for (double tp : tps ? new double[]{0.05, 0.10, 0.20} : new double[]{0}) {
                        variants.add(new Variant(String.format(Locale.ROOT, "do %.2fx, paczka %2.0f%%%s%s", cap, packet * 100,
                                stop > 0 ? String.format(Locale.ROOT, ", SL %.0f%%", stop * 100) : "",
                                tp > 0 ? String.format(Locale.ROOT, ", TP +%.0f%%", tp * 100) : ""), cap, packet, stop, tp));
                    }
                }
            }
        }

        for (Market m : markets) {
            System.out.printf("%n══ %s · %d okien ══%n", m.name(), m.windows().size());
            System.out.println("wariant                         | kapitał / HODL: średnio, mediana, najgorzej, najlepiej | lepszy od HODL | sztuki / HODL (średnio) | likwidacje | najbliżej likw. | funding (śr. USD) | maks. DD (najgorsze) | zakupy / spłaty / SL (śr.)");
            for (Variant v : variants) {
                double[] ratio = new double[m.windows().size()];
                double[] units = new double[m.windows().size()];
                int liq = 0;
                int wins = 0;
                double closest = 1;
                double funding = 0;
                double dd = 0;
                double buys = 0;
                double repays = 0;
                double stops = 0;
                for (int w = 0; w < m.windows().size(); w++) {
                    Outcome o = run(m, v, m.windows().get(w)[0], m.windows().get(w)[1]);
                    ratio[w] = o.equity() / o.holdEquity();
                    units[w] = o.units() / o.holdUnits();
                    liq += o.liquidated() ? 1 : 0;
                    wins += ratio[w] > 1 + 1e-9 ? 1 : 0;
                    closest = Math.min(closest, o.liquidated() ? 0 : o.closest());
                    funding += o.funding();
                    dd = Math.max(dd, o.maxDd());
                    buys += o.buys();
                    repays += o.repays();
                    stops += o.stops();
                }
                int n = ratio.length;
                double[] sorted = ratio.clone();
                Arrays.sort(sorted);
                System.out.printf(Locale.ROOT, "%-31s | %.3f  %.3f  %.3f  %.3f                         | %2d z %2d        | %.3f                   | %2d         | %3.0f%%            | %5.0f            | %3.0f%%                 | %.1f / %.1f / %.1f%n",
                        v.name(), Arrays.stream(ratio).average().orElse(Double.NaN), sorted[n / 2], sorted[0], sorted[n - 1], wins, n,
                        Arrays.stream(units).average().orElse(Double.NaN), liq, closest * 100, funding / n, dd * 100, buys / n, repays / n, stops / n);
            }
        }
    }

    static Outcome run(Market m, Variant v, Instant from, Instant to) {
        double start = AccumulationZoneFilterBacktest.priceAt(m.d1(), from);
        double units = CAPITAL / start;
        double holdUnits = units;
        double loan = 0;
        double overlayUnits = 0;
        double overlayCost = 0;
        double funding = 0;
        double closest = 1;
        double peak = CAPITAL;
        double maxDd = 0;
        boolean liquidated = false;
        int buys = 0;
        int repays = 0;
        int stops = 0;
        int ai = 0;
        List<Alert> alerts = m.alerts();
        while (ai < alerts.size() && !alerts.get(ai).time().isAfter(from)) {
            ai++;
        }
        double last = start;
        // walked hour by hour; a stop or take profit only on hours that start after the overlay last changed, so a
        // high or low earlier in the same hour as a buy can never close it (no look-ahead)
        Instant changed = from;
        for (Bar day : m.path()) {
            Instant close = day.closeTime().toInstant();
            if (!close.isAfter(from) || !day.openTime().toInstant().isBefore(to)) {
                continue;
            }
            while (!liquidated && ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                double p = a.price();
                double equity = units * p - loan;
                if (a.buy()) {
                    double room = v.cap() * equity - units * p;
                    double add = Math.min(v.packet() * equity, room);
                    if (add >= 10) {
                        changed = a.time();
                        units += add / p;
                        overlayUnits += add / p;
                        overlayCost += add;
                        loan += add;
                        buys++;
                    }
                } else if (loan > 0) {
                    units -= loan / p;
                    loan = 0;
                    overlayUnits = 0;
                    overlayCost = 0;
                    repays++;
                }
            }
            if (liquidated) {
                break;
            }
            // the overlay's stop, touched by the day's low
            boolean after = !day.openTime().toInstant().isBefore(changed);
            if (after && v.stop() > 0 && loan > 0 && overlayUnits > 0) {
                double stopPrice = overlayCost / overlayUnits * (1 - v.stop());
                if (day.low() <= stopPrice) {
                    units -= loan / stopPrice;
                    loan = 0;
                    overlayUnits = 0;
                    overlayCost = 0;
                    stops++;
                }
            }
            // the overlay's take profit, touched by the day's high: repay the loan there, the rest stays as coins
            if (after && v.tp() > 0 && loan > 0 && overlayUnits > 0) {
                double tpPrice = overlayCost / overlayUnits * (1 + v.tp());
                if (day.high() >= tpPrice) {
                    units -= loan / tpPrice;
                    loan = 0;
                    overlayUnits = 0;
                    overlayCost = 0;
                    repays++;
                }
            }
            double daily = loan * APR / (365 * 24);
            loan += daily;
            funding += daily;
            if (loan > 0) {
                double liqPrice = loan / (units * (1 - m.maintenance()));
                if (day.low() <= liqPrice) {
                    liquidated = true;
                    units = 0;
                    loan = 0;
                    break;
                }
                closest = Math.min(closest, (day.low() - liqPrice) / day.low());
            }
            double equity = units * day.close() - loan;
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, 1 - equity / peak);
            last = day.close();
        }
        double equity = liquidated ? 0 : units * last - loan;
        double netUnits = liquidated ? 0 : units - loan / last;
        return new Outcome(equity, netUnits, holdUnits * last, holdUnits, liquidated, closest, funding, liquidated ? 1 : maxDd,
                buys, repays, stops);
    }

    static List<Alert> alerts(Function<String, List<Bar>> tf, String bc, String bw, double bcb, double bwb,
                              String sc, String sw, double scb, double swb) {
        var b = new MomentumAccumulationSimulator(new Config(bcb, bwb, 1, 3)).run(tf.apply("M5"), tf.apply(bw), tf.apply(bc));
        var s = new MomentumAccumulationSimulator(new Config(scb, swb, 1, 3)).run(SignalMirror.bars(tf.apply("M5")),
                SignalMirror.bars(tf.apply(sw)), SignalMirror.bars(tf.apply(sc)));
        return AccumulationZoneFilterBacktest.merge(
                b.buys().stream().map(x -> new Alert(x.time().toInstant(), true, x.price())).toList(),
                s.buys().stream().map(x -> new Alert(x.time().toInstant(), false, 1 / x.price())).toList());
    }

    static List<Instant[]> windows(LocalDate first, LocalDate end, int months, int step) {
        List<Instant[]> out = new ArrayList<>();
        for (LocalDate s = first; !s.plusMonths(months).isAfter(end); s = s.plusMonths(step)) {
            out.add(new Instant[]{s.atStartOfDay(ZoneOffset.UTC).toInstant(), s.plusMonths(months).atStartOfDay(ZoneOffset.UTC).toInstant()});
        }
        return out;
    }
}
