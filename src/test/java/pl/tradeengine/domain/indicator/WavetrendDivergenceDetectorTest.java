package pl.tradeengine.domain.indicator;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.indicator.WavetrendDivergenceDetector.Divergence;
import pl.tradeengine.domain.model.Direction;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

class WavetrendDivergenceDetectorTest {

    // --- syntetycznie: oscylator i ceny podawane wprost ---

    /** Podaje kolejne swiece; zwraca indeksy swiec, na ktorych potwierdzila sie dywergencja. */
    private static List<String> feed(WavetrendDivergenceDetector detector, double[] osc, double[] high, double[] low) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < osc.length; i++) {
            int bar = i;
            detector.next(osc[i], high[i], low[i]).ifPresent(d -> out.add(bar + ":" + d.direction()));
        }
        return out;
    }

    private static double[] flat(int n, double value) {
        double[] a = new double[n];
        java.util.Arrays.fill(a, value);
        return a;
    }

    /**
     * Dwa dolki oscylatora (na swiecach 6 i 14), drugi wyzej; cena na drugim nizej. Kazdy dolek ma
     * 5 wyzszych swiec przed i 1 po — wiec potwierdza sie na swiecy 7 i 15.
     */
    private static double[][] bullishSetup(double secondOsc, double secondLow) {
        int n = 20;
        double[] osc = flat(n, 0);
        double[] high = flat(n, 110);
        double[] low = flat(n, 100);
        osc[6] = -50; low[6] = 90;
        osc[14] = secondOsc; low[14] = secondLow;
        return new double[][]{osc, high, low};
    }

    @Test
    void reportsARegularBullishDivergence_onTheCandleAfterThePivot() {
        double[][] s = bullishSetup(-30, 85);

        assertThat(feed(new WavetrendDivergenceDetector(), s[0], s[1], s[2])).containsExactly("15:LONG");
    }

    @Test
    void carriesThePivotValuesAndTheDistanceBetweenPivots() {
        double[][] s = bullishSetup(-30, 85);
        WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        Divergence found = null;
        for (int i = 0; i < s[0].length; i++) {
            Optional<Divergence> d = detector.next(s[0][i], s[1][i], s[2][i]);
            if (d.isPresent()) {
                found = d.get();
            }
        }

        assertThat(found).isNotNull();
        assertThat(found.oscPivot()).isEqualTo(-30);
        assertThat(found.oscPrevious()).isEqualTo(-50);
        assertThat(found.pricePivot()).isEqualTo(85);
        assertThat(found.pricePrevious()).isEqualTo(90);
        // potwierdzenia na swiecach 7 i 15: barssince(plFound[1]) = 15 - 7 - 1
        assertThat(found.barsBetween()).isEqualTo(7);
    }

    @Test
    void aLowerOscillatorLowIsNotARegularDivergence() {
        // oscylator nizszy dolek i cena nizszy dolek — zgodnosc, nie dywergencja
        double[][] s = bullishSetup(-70, 85);

        assertThat(feed(new WavetrendDivergenceDetector(), s[0], s[1], s[2])).isEmpty();
    }

    @Test
    void aHiddenDivergenceIsNotReported() {
        // oscylator nizszy dolek, cena wyzszy — ukryta bycza; w skrypcie plotHiddenBull = false
        double[][] s = bullishSetup(-70, 95);

        assertThat(feed(new WavetrendDivergenceDetector(), s[0], s[1], s[2])).isEmpty();
    }

    @Test
    void noThresholds_aDivergenceFarFromOversoldCounts() {
        // Cipher wymaga wt2 <= -65 (albo -40); tu dolki sa przy -5 i -3.
        double[][] s = bullishSetup(-3, 85);
        s[0][6] = -5;

        assertThat(feed(new WavetrendDivergenceDetector(), s[0], s[1], s[2])).containsExactly("15:LONG");
    }

    @Test
    void reportsARegularBearishDivergenceSymmetrically() {
        int n = 20;
        double[] osc = flat(n, 0);
        double[] high = flat(n, 110);
        double[] low = flat(n, 100);
        osc[6] = 60; high[6] = 120;
        osc[14] = 40; high[14] = 125;

        assertThat(feed(new WavetrendDivergenceDetector(), osc, high, low)).containsExactly("15:SHORT");
    }

    @Test
    void aPivotNeedsFiveHigherCandlesBeforeAndOneAfter() {
        double[][] s = bullishSetup(-30, 85);
        s[0][10] = -40; // swieca 10 nizsza niz drugi dolek, 4 swiece przed nim — psuje lewa strone

        assertThat(feed(new WavetrendDivergenceDetector(), s[0], s[1], s[2])).isEmpty();
    }

    @Test
    void theClosestPossiblePairOfPivotsIsSixCandlesApart_soTheLowerBoundOfTwoNeverBinds() {
        // Drugi dolek musi byc nizszy niz 5 swiec przed nim, a dywergencja wymaga, zeby byl WYZSZY
        // od poprzedniego dolka — wiec poprzedni lezy co najmniej 6 swiec wczesniej i barssince
        // wynosi co najmniej 5. Granica "2" z _inRange jest w Pine, ale na dolkach nie dziala.
        int n = 16;
        double[] osc = flat(n, 0);
        double[] high = flat(n, 110);
        double[] low = flat(n, 100);
        osc[0] = 10; osc[1] = 10; osc[2] = 10; osc[3] = 10; osc[4] = 10;
        osc[5] = -50; low[5] = 90;
        osc[11] = -30; low[11] = 85;
        WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        Divergence found = null;
        for (int i = 0; i < n; i++) {
            Optional<Divergence> d = detector.next(osc[i], high[i], low[i]);
            if (d.isPresent()) {
                found = d.get();
            }
        }

        assertThat(found).isNotNull();
        assertThat(found.barsBetween()).isEqualTo(5);
    }

    @Test
    void thePreviousPivotMustBeAtMostOneHundredCandlesBack() {
        // potwierdzenia na swiecach 7 i 7 + 101 + 1: barssince = 101 > 100
        int second = 6 + 102;
        int n = second + 6;
        double[] osc = flat(n, 0);
        double[] high = flat(n, 110);
        double[] low = flat(n, 100);
        osc[6] = -50; low[6] = 90;
        osc[second] = -30; low[second] = 85;
        assertThat(feed(new WavetrendDivergenceDetector(), osc, high, low)).isEmpty();

        // o jedna swiece blizej: barssince = 100 — jeszcze sie liczy
        double[] osc2 = flat(n, 0);
        double[] low2 = flat(n, 100);
        osc2[6] = -50; low2[6] = 90;
        osc2[second - 1] = -30; low2[second - 1] = 85;
        assertThat(feed(new WavetrendDivergenceDetector(), osc2, high, low2)).containsExactly(second + ":LONG");
    }

    @Test
    void comparesWithThePreviousPivot_notWithTheDeepestOne() {
        // valuewhen(plFound, ..., 1): poprzedni dolek, nawet jesli wczesniej byl glebszy
        int n = 30;
        double[] osc = flat(n, 0);
        double[] high = flat(n, 110);
        double[] low = flat(n, 100);
        osc[6] = -80; low[6] = 80;    // gleboki, cena nisko
        osc[14] = -20; low[14] = 95;  // plytszy, cena wyzej — brak dywergencji
        osc[22] = -10; low[22] = 90;  // wzgledem 14: osc wyzej, cena nizej — dywergencja
        assertThat(feed(new WavetrendDivergenceDetector(), osc, high, low)).containsExactly("23:LONG");
    }

    @Test
    void needsSevenCandlesBeforeAnythingCanBeReported() {
        WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        for (int i = 0; i < 6; i++) {
            assertThat(detector.next(i % 2 == 0 ? -10 : 10, 1, 1)).isEmpty();
        }
    }

    // --- prawdziwe dane: alerty TradingView z wykresow, ktore na TV sa z Hyperliquid ---

    /** Jedna seria z pliku: rynek, interwal, swiece i alerty TV (zamkniecie swiecy, kierunek). */
    private record Series(String ticker, String timeframe, long firstAlert, List<double[]> candles, Set<String> alerts) {
    }

    private static List<Series> load() throws IOException {
        List<Series> all = new ArrayList<>();
        Series current = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                WavetrendDivergenceDetectorTest.class.getResourceAsStream("/hyperliquid/tv-divergences-hl-charts.csv"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] f = line.split(",");
                switch (f[0]) {
                    case "SERIES" -> {
                        current = new Series(f[1], f[3], Long.parseLong(f[4]), new ArrayList<>(), new TreeSet<>());
                        all.add(current);
                    }
                    case "CANDLE" -> current.candles().add(new double[]{Long.parseLong(f[1]),
                            Double.parseDouble(f[2]), Double.parseDouble(f[3]), Double.parseDouble(f[4]),
                            Double.parseDouble(f[5])});
                    case "ALERT" -> current.alerts().add(Instant.ofEpochSecond(Long.parseLong(f[1])) + " " + f[2]);
                    default -> { }
                }
            }
        }
        return all;
    }

    private static final Map<String, Long> SECONDS = Map.of("H1", 3600L, "H2", 7200L, "H4", 14400L);

    /** Dywergencje policzone na swiecach serii, od swiecy przed pierwszym alertem TV. */
    private static Set<String> computed(Series series) {
        long sec = SECONDS.get(series.timeframe());
        WaveTrendIndicator wt = new WaveTrendIndicator(9, 12, 3);
        WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        Set<String> out = new TreeSet<>();
        for (double[] c : series.candles()) {
            BigDecimal hlc3 = BigDecimal.valueOf(c[2]).add(BigDecimal.valueOf(c[3])).add(BigDecimal.valueOf(c[4]))
                    .divide(BigDecimal.valueOf(3), MathContext.DECIMAL64);
            double wt1 = wt.next(hlc3).wt1();
            long close = (long) c[0] + sec;
            detector.next(wt1, c[2], c[3]).ifPresent(d -> {
                if (close >= series.firstAlert() - sec) {
                    out.add(Instant.ofEpochSecond(close) + " " + d.direction());
                }
            });
        }
        return out;
    }

    @Test
    void reproducesEveryTradingViewAlertOnTheSameData_toTheCandle() throws IOException {
        int alerts = 0;
        for (Series series : load()) {
            assertThat(computed(series)).as("%s %s", series.ticker(), series.timeframe())
                    .containsAll(series.alerts());
            alerts += series.alerts().size();
        }
        assertThat(alerts).isEqualTo(80);
    }

    @Test
    void findsNothingTradingViewDidNotSend_exceptOneMissedWebhook() throws IOException {
        // Jedyna nadwyzka z porownania 2026-11-28: TV nie przyslal tej dywergencji, choc na tych
        // samych danych ja liczy — najpewniej zgubiony webhook, nie inna logika.
        Set<String> extra = new TreeSet<>();
        for (Series series : load()) {
            Set<String> mine = computed(series);
            mine.removeAll(series.alerts());
            mine.forEach(e -> extra.add(series.ticker() + " " + series.timeframe() + " " + e));
        }

        assertThat(extra).containsExactly("XYZ100USDC.P H4 2026-10-24T20:00:00Z LONG");
    }

    @Test
    void aDetectorFedTheSameCandlesTwiceGivesTheSameDivergences() throws IOException {
        Series series = load().get(1);

        assertThat(computed(series)).isEqualTo(computed(series));
    }
}
