package pl.tradeengine.backtest;

import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Alert;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.SignalMirror;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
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
import java.util.List;
import java.util.Locale;

/**
 * The money plan for TAO ({@code docs/momentum-accumulation-research.md} 3.28): 1000 USD, price today ~150, a buying
 * zone down to 125 or 100, survival at 100 or 70; the floor budget, 30% base, 2x cap or spot (1x), no top-up. TAO on Hyperliquid
 * allows at most 5x, so the maintenance margin is 10% (BTC: 40x, 1.25%) — liquidation comes much closer.
 *
 * <ol>
 *   <li><b>The ladder</b>: a straight fall from 150 with one buy per 2.5% level — what is bought down to each price,
 *       at what average, with what leverage and liquidation price, and the equity at prices below the floor.</li>
 *   <li><b>History</b>: the chosen pair (buy H8 &gt; M10 &gt; M5 −60/−50, sell D2 &gt; M10 &gt; M5 +30/+40, part 3.27) on
 *       CRYPTO:TAOBUSD, windows of 12 months starting every month 2023-11 … 2025-12, the levels relative to the
 *       window's start price (125/150, 100/150, 70/150 of it). Equity against holding 1000 USD of TAO.</li>
 * </ol>
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.TaoPlanBacktest</pre>
 */
public class TaoPlanBacktest {

    static final double START = 1000;
    static final double PRICE = 150;
    static final double MAINTENANCE = 0.10;
    static final int MONTHS = 12;

    record Plan(String name, double target, double floor, double maxLeverage) {}

    static final List<Plan> PLANS = List.of(
            new Plan("2x: strefa do 125, przetrwanie 100", 125, 100, 2.0),
            new Plan("2x: strefa do 125, przetrwanie 70", 125, 70, 2.0),
            new Plan("2x: strefa do 100, przetrwanie 70", 100, 70, 2.0),
            new Plan("2x: strefa i przetrwanie 100", 100, 100, 2.0),
            new Plan("spot: strefa do 125, przetrwanie 70", 125, 70, 1.0),
            new Plan("spot: strefa do 100, przetrwanie 70", 100, 70, 1.0),
            new Plan("spot: strefa i przetrwanie 100", 100, 100, 1.0));

    static AccumulationLedger.Settings settings(Plan p) {
        return new AccumulationLedger.Settings(START, p.floor(), p.target(), 0.7, p.maxLeverage(), 0.3, 2.5, 0.1095, 30, MAINTENANCE, 10,
                List.of(), AccumulationLedger.SellMode.REPAY_LOAN);
    }

    public static void main(String[] args) throws Exception {
        ladder();
        history();
    }

    static void ladder() {
        System.out.println("══ DRABINKA: prosty spadek od 150, jeden zakup na każde 2,5% ══");
        double[] marks = {125, 100, 85, 70, 60, 50, 40};
        for (Plan p : PLANS) {
            AccumulationLedger ledger = new AccumulationLedger(settings(p), AccumulationLedger.State.start(START, Instant.EPOCH));
            System.out.printf(Locale.ROOT, "%n%s (strata przy %.0f maks. 70%%, likwidacja przy 10%% depozytu)%n", p.name(), p.floor());
            System.out.println("  cena | kupione razem | TAO     | śr. cena | lewar | pożyczka | cena likwidacji | kapitał (vs 1000)");
            int mi = 0;
            double liquidatedAt = Double.NaN;
            for (double price = PRICE * 0.975; price > 30; price *= 0.975) {
                if (!ledger.state().liquidated()) {
                    ledger.buy(price, Instant.EPOCH);
                    if (ledger.liquidateIfBelow(price, Instant.EPOCH).isPresent()) {
                        liquidatedAt = price;
                    }
                }
                while (mi < marks.length && price <= marks[mi] * 1.0001) {
                    var st = ledger.state();
                    var snap = ledger.snapshot(marks[mi]);
                    System.out.printf(Locale.ROOT, "  %4.0f | %7.0f USD   | %7.3f | %8.2f | %4.2fx | %6.0f   | %s | %5.0f (%+.0f%%)%n",
                            marks[mi], st.spentUsd(), st.btc(), st.btc() > 0 ? st.spentUsd() / st.btc() : Double.NaN,
                            snap.leverage(), snap.loan(), st.liquidated() ? String.format(Locale.ROOT, "ZLIKWIDOWANE przy %.0f", liquidatedAt)
                                    : String.format(Locale.ROOT, "%6.1f (%+3.0f%%)", ledger.liquidationPrice(),
                                    (ledger.liquidationPrice() / marks[mi] - 1) * 100),
                            st.liquidated() ? 0 : snap.equity(), ((st.liquidated() ? 0 : snap.equity()) / START - 1) * 100);
                    mi++;
                }
            }
        }
    }

    static void history() {
        AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2023, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        List<PriceCandle> m5;
        try {
            m5 = new HistoricalCandleLoader().loadFromCsv(Path.of("data/tao_m5.csv"), new Symbol("TAOBUSD"), Timeframe.M5);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        List<Bar> e = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(5));
        List<Bar> m10 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofMinutes(10));
        List<Bar> h8 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofHours(8));
        List<Bar> d2 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofDays(2));
        List<Bar> d1 = AccumulationTimeframeGridBacktest.bars(m5, Duration.ofDays(1));
        var b = new MomentumAccumulationSimulator(new Config(-60, -50, 1, 3)).run(e, m10, h8);
        var s = new MomentumAccumulationSimulator(new Config(-30, -40, 1, 3)).run(SignalMirror.bars(e), SignalMirror.bars(m10), SignalMirror.bars(d2));
        List<Alert> alerts = AccumulationZoneFilterBacktest.merge(
                b.buys().stream().map(x -> new Alert(x.time().toInstant(), true, x.price())).toList(),
                s.buys().stream().map(x -> new Alert(x.time().toInstant(), false, 1 / x.price())).toList());

        System.out.printf("%n══ HISTORIA: %d-miesięczne okna co miesiąc, poziomy względem ceny startu ══%n", MONTHS);
        System.out.print("start    cena  |");
        PLANS.forEach(p -> System.out.printf(" %-34s|", p.name().substring(0, Math.min(34, p.name().length()))));
        System.out.println();
        int n = PLANS.size();
        List<double[]> ratios = new ArrayList<>();
        int[] liquidations = new int[n];
        int[] belowFloor = new int[n];
        double[] closest = new double[n];
        double[] worstDd = new double[n];
        Arrays.fill(closest, 1);
        for (LocalDate start = LocalDate.of(2023, 11, 1); !start.plusMonths(MONTHS).isAfter(LocalDate.of(2026, 12, 1)); start = start.plusMonths(1)) {
            Instant from = start.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant to = start.plusMonths(MONTHS).atStartOfDay(ZoneOffset.UTC).toInstant();
            double startPrice = AccumulationZoneFilterBacktest.priceAt(d1, from);
            double minLow = d1.stream().filter(x -> !x.closeTime().toInstant().isBefore(from) && x.openTime().toInstant().isBefore(to))
                    .mapToDouble(Bar::low).min().orElse(startPrice);
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%s %6.1f |", start.toString().substring(0, 7), startPrice));
            double[] r = new double[n];
            for (int v = 0; v < n; v++) {
                Plan p = PLANS.get(v);
                var o = run(d1, alerts, from, to, startPrice, new Plan(p.name(), startPrice * p.target() / PRICE, startPrice * p.floor() / PRICE, p.maxLeverage()));
                r[v] = o[0] / o[1];
                liquidations[v] += o[3] > 0 ? 1 : 0;
                closest[v] = Math.min(closest[v], o[3] > 0 ? 0 : o[4]);
                worstDd[v] = Math.max(worstDd[v], o[2]);
                belowFloor[v] += minLow < startPrice * p.floor() / PRICE ? 1 : 0;
                line.append(String.format(Locale.ROOT, " %5.0f / %5.0f (%.2f) DD %3.0f%%%s |", o[0], o[1], r[v], o[2] * 100,
                        o[3] > 0 ? " LIKW" : String.format(Locale.ROOT, " lk %2.0f%%", o[4] * 100)));
            }
            line.append(String.format(Locale.ROOT, " dołek %+.0f%%", (minLow / startPrice - 1) * 100));
            ratios.add(r);
            System.out.println(line);
        }
        System.out.println();
        for (int v = 0; v < n; v++) {
            final int i = v;
            double[] r = ratios.stream().mapToDouble(x -> x[i]).sorted().toArray();
            System.out.printf(Locale.ROOT, "%-38s kapitał/hold: średnio %.3f, mediana %.3f, najgorzej %.3f, najlepiej %.3f · lepszy od holdu w %d z %d · "
                            + "cena pod przetrwaniem w %d oknach · likwidacje %d · najbliżej likwidacji %.0f%% · najgorsze obsunięcie %.0f%%%n",
                    PLANS.get(v).name(), Arrays.stream(r).average().orElse(Double.NaN), r[r.length / 2], r[0], r[r.length - 1],
                    Arrays.stream(r).filter(x -> x > 1).count(), r.length, belowFloor[v], liquidations[v], closest[v] * 100, worstDd[v] * 100);
        }
    }

    /** {equity, hold, maxDrawdown, liquidated (1/0), closest distance to liquidation} at the end of the window. */
    static double[] run(List<Bar> d1, List<Alert> alerts, Instant from, Instant to, double start, Plan plan) {
        AccumulationLedger ledger = new AccumulationLedger(settings(plan), AccumulationLedger.State.start(START, from));
        double holdUnits = START / start;
        int ai = 0;
        while (ai < alerts.size() && alerts.get(ai).time().isBefore(from)) {
            ai++;
        }
        double peak = START;
        double maxDd = 0;
        double closest = 1;
        double last = start;
        for (Bar day : d1) {
            Instant close = day.closeTime().toInstant();
            if (close.isBefore(from) || !day.openTime().toInstant().isBefore(to)) {
                continue;
            }
            while (ai < alerts.size() && !alerts.get(ai).time().isAfter(close)) {
                Alert a = alerts.get(ai++);
                if (ledger.state().liquidated()) {
                    continue;
                }
                if (a.buy()) {
                    ledger.buy(a.price(), a.time());
                } else {
                    ledger.sell(a.price(), a.time());
                }
            }
            ledger.accrueFunding(day.close(), Duration.ofDays(1));
            ledger.liquidateIfBelow(day.low(), close);
            double liq = ledger.liquidationPrice();
            if (liq > 0 && !ledger.state().liquidated()) {
                closest = Math.min(closest, (day.low() - liq) / day.low());
            }
            double equity = ledger.state().liquidated() ? 0 : ledger.snapshot(day.close()).equity();
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, 1 - equity / peak);
            last = day.close();
        }
        double equity = ledger.state().liquidated() ? 0 : ledger.snapshot(last).equity();
        return new double[]{equity, holdUnits * last, maxDd, ledger.state().liquidated() ? 1 : 0, closest};
    }
}
