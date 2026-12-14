package pl.tradeengine.backtest;

import pl.tradeengine.backtest.AccumulationZoneFilterBacktest.Alert;
import pl.tradeengine.backtest.OverlayBacktest.Market;
import pl.tradeengine.backtest.OverlayBacktest.Outcome;
import pl.tradeengine.backtest.OverlayBacktest.Variant;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Bar;
import pl.tradeengine.backtest.loader.HistoricalCandleLoader;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.nio.file.Path;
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
 * How deep BTC fell after the first H8 buy alert, and whether a 1x core with a leveraged overlay up to 2x survives the
 * bull market ({@code docs/momentum-accumulation-research.md} 3.30). CRYPTO:BTCUSD 2022–2025 like the grid backtests, the H8 pair
 * (buy H8 &gt; M10 &gt; M5 −50/−50, sell H12 &gt; M10 &gt; M5 +50/+40).
 *
 * <ol>
 *     <li>Loan episodes: from the first buy after a sale (when the overlay's loan would start) to the next sale (when it
 *     is repaid) — the lowest H1 low in between against the first buy's price, and against the bull/bear phase.</li>
 *     <li>{@link OverlayBacktest#run} with the cap at 2x, started on the 1st of every month of a bull market and held to
 *     its top: liquidations, the closest approach, capital / HODL.</li>
 * </ol>
 *
 * <pre>MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.OverlayBullDrawdownBacktest</pre>
 */
public class OverlayBullDrawdownBacktest {

    /** Cycle low to cycle top (Binance daily closes), the bull markets the data covers. */
    record Phase(String name, Instant from, Instant to) {}

    static final List<Phase> BULLS = List.of(
            new Phase("bessa 2022 (do dołka 15,5k)", day(2022, 6, 15), day(2022, 11, 21)),
            new Phase("hossa 2022-11 → 2025-10 (15,5k → 126k)", day(2022, 11, 21), day(2025, 10, 6)),
            new Phase("po szczycie (10–12.2025)", day(2025, 10, 6), day(2026, 1, 1)));
    static final Instant END = day(2026, 1, 1);

    public static void main(String[] args) throws Exception {
        // the data and start of the grid backtests: CRYPTO:BTCUSD M5 from 2022-04, simulated from 2022-06-15
        AccumulationTimeframeGridBacktest.SIM_FROM = ZonedDateTime.of(2022, 6, 15, 0, 0, 0, 0, ZoneOffset.UTC);
        List<PriceCandle> btc = new HistoricalCandleLoader().loadFromCsv(Path.of("data/btc_m5.csv"), new Symbol("BTCUSD"), Timeframe.M5);
        Map<String, List<Bar>> b = new HashMap<>();
        Function<String, List<Bar>> bt = n -> b.computeIfAbsent(n, k -> AccumulationTimeframeGridBacktest.bars(btc, AccumulationTimeframeGridBacktest.TF.get(k)));
        List<Alert> alerts = OverlayBacktest.alerts(bt, "H8", "M10", -50, -50, "H12", "M10", -50, -40);
        List<Bar> h1 = bt.apply("H1");

        episodes(alerts, h1);

        // a start on the 1st of every month from 2022-07 to 2025-06, held to the top and to the end of 2025
        for (Instant end : new Instant[]{BULLS.get(1).to(), END}) {
            List<Instant[]> windows = new ArrayList<>();
            for (LocalDate s = LocalDate.of(2022, 7, 1); !s.isAfter(LocalDate.of(2025, 6, 1)); s = s.plusMonths(1)) {
                windows.add(new Instant[]{s.atStartOfDay(ZoneOffset.UTC).toInstant(), end});
            }
            String name = "start 1. dnia każdego miesiąca 2022-07…2025-06, koniec " + LocalDate.ofInstant(end, ZoneOffset.UTC);
            Market m = new Market(name, bt.apply("D1"), h1, alerts, 0.0125, windows);
            System.out.printf("%n══ %s · %d startów ══%n", name, windows.size());
            System.out.println("wariant                         | kapitał/HODL śr. | mediana | najgorzej | lepszy od HODL | likwidacje | najbliżej likw. | starty zlikwidowane");
            for (double cap : new double[]{1.25, 1.5, 2.0}) {
                for (double packet : new double[]{0.10, 0.25}) {
                    for (double tp : new double[]{0, 0.05, 0.10, 0.20}) {
                        Variant v = new Variant(String.format(Locale.ROOT, "do %.2fx, paczka %2.0f%%%s", cap, packet * 100,
                                tp > 0 ? String.format(Locale.ROOT, ", TP +%.0f%%", tp * 100) : ""), cap, packet, 0, tp);
                        double[] ratio = new double[windows.size()];
                        int liq = 0;
                        int wins = 0;
                        double closest = 1;
                        List<String> liquidatedStarts = new ArrayList<>();
                        for (int w = 0; w < windows.size(); w++) {
                            Outcome o = OverlayBacktest.run(m, v, windows.get(w)[0], windows.get(w)[1]);
                            ratio[w] = o.equity() / o.holdEquity();
                            wins += ratio[w] > 1 + 1e-9 ? 1 : 0;
                            if (o.liquidated()) {
                                liq++;
                                liquidatedStarts.add(LocalDate.ofInstant(windows.get(w)[0], ZoneOffset.UTC).toString().substring(0, 7));
                            } else {
                                closest = Math.min(closest, o.closest());
                            }
                        }
                        double[] sorted = ratio.clone();
                        Arrays.sort(sorted);
                        System.out.printf(Locale.ROOT, "%-31s | %.3f            | %.3f   | %.3f     | %2d z %2d        | %2d         | %3.0f%%            | %s%n",
                                v.name(), Arrays.stream(ratio).average().orElse(Double.NaN), sorted[sorted.length / 2], sorted[0],
                                wins, ratio.length, liq, closest * 100, liquidatedStarts.isEmpty() ? "-" : String.join(" ", liquidatedStarts));
                    }
                }
            }
        }
    }

    /** First buy after a sale → next sale: the deepest H1 low in between, against the first buy's price. */
    static void episodes(List<Alert> alerts, List<Bar> h1) {
        System.out.println("══ Epizody pożyczki (pierwszy zakup po sprzedaży → następna sprzedaż), BTC H8>M10>M5 −50/−50, sprzedaż H12>M10>M5 ══");
        System.out.println("pierwszy zakup      | cena     | zakupy | najniżej przed sprzedażą      | spadek od 1. zakupu | od najniższego zakupu | sprzedaż            | cena     | faza");
        List<double[]> byPhase = new ArrayList<>();
        int i = 0;
        double[] worst = new double[BULLS.size() + 1];
        String[] worstAt = new String[BULLS.size() + 1];
        while (i < alerts.size()) {
            while (i < alerts.size() && !alerts.get(i).buy()) {
                i++;
            }
            if (i >= alerts.size()) {
                break;
            }
            Alert first = alerts.get(i);
            if (!first.time().isBefore(END)) {
                break;
            }
            double lowestBuy = first.price();
            int buys = 0;
            while (i < alerts.size() && alerts.get(i).buy()) {
                lowestBuy = Math.min(lowestBuy, alerts.get(i).price());
                buys++;
                i++;
            }
            Alert sale = i < alerts.size() ? alerts.get(i) : null;
            Instant end = sale == null ? Instant.MAX : sale.time();
            double low = Double.MAX_VALUE;
            Instant lowAt = null;
            for (Bar h : h1) {
                Instant open = h.openTime().toInstant();
                if (!open.isBefore(first.time()) && open.isBefore(end) && h.low() < low) {
                    low = h.low();
                    lowAt = open;
                }
            }
            double drop = 1 - low / first.price();
            int phase = phaseOf(first.time());
            if (drop > worst[phase]) {
                worst[phase] = drop;
                worstAt[phase] = first.time().toString().substring(0, 10);
            }
            if (drop >= 0.20) {
                System.out.printf(Locale.ROOT, "%s | %8.0f | %6d | %8.0f %s | %6.1f%%             | %6.1f%%               | %s | %8s | %s%n",
                        first.time().toString().substring(0, 16), first.price(), buys, low, lowAt.toString().substring(0, 16),
                        drop * 100, (1 - low / lowestBuy) * 100,
                        sale == null ? "(brak)          " : sale.time().toString().substring(0, 16),
                        sale == null ? "-" : String.format(Locale.ROOT, "%.0f", sale.price()),
                        phase < BULLS.size() ? BULLS.get(phase).name() : "poza okresem");
            }
        }
        System.out.println("(pokazane epizody ze spadkiem ≥ 20%)");
        for (int p = 0; p <= BULLS.size(); p++) {
            System.out.printf(Locale.ROOT, "największy spadek od 1. zakupu — %s: %.1f%% (epizod od %s)%n",
                    p < BULLS.size() ? BULLS.get(p).name() : "poza okresem", worst[p] * 100, worstAt[p]);
        }
    }

    static int phaseOf(Instant t) {
        for (int p = 0; p < BULLS.size(); p++) {
            if (!t.isBefore(BULLS.get(p).from()) && t.isBefore(BULLS.get(p).to())) {
                return p;
            }
        }
        return BULLS.size();
    }

    static Instant day(int y, int m, int d) {
        return LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
