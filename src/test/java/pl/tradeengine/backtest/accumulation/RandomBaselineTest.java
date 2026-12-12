package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class RandomBaselineTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);
    private static final LocalDate FIRST = LocalDate.of(2026, 1, 1);
    private static final int DAYS = 90;   // January – March

    @Test
    void drawsTheRequestedNumberOfBuysInsideEachMonth() {
        RandomBaseline baseline = baseline();
        Map<YearMonth, Integer> perMonth = new LinkedHashMap<>();
        perMonth.put(JAN, 3);
        perMonth.put(JAN.plusMonths(1), 0);
        perMonth.put(JAN.plusMonths(2), 5);

        List<Signal> drawn = baseline.draw(perMonth, new SplittableRandom(7));

        Map<YearMonth, Long> counted = drawn.stream().collect(Collectors.groupingBy(
                s -> YearMonth.from(s.time().atZone(ZoneOffset.UTC)), Collectors.counting()));
        assertThat(counted).containsOnly(Map.entry(JAN, 3L), Map.entry(JAN.plusMonths(2), 5L));
    }

    @Test
    void theSameSeedGivesTheSameEdges() {
        RandomBaseline baseline = baseline();
        AccumulationScorer scorer = scorer();
        List<Signal> signals = List.of(new Signal(FIRST.plusDays(3).atTime(9, 0).toInstant(ZoneOffset.UTC), 103),
                new Signal(FIRST.plusDays(40).atTime(9, 0).toInstant(ZoneOffset.UTC), 140));

        double[] a = baseline.edges(scorer, signals, JAN, JAN.plusMonths(3), 50, 42);
        double[] b = baseline.edges(scorer, signals, JAN, JAN.plusMonths(3), 50, 42);
        double[] c = baseline.edges(scorer, signals, JAN, JAN.plusMonths(3), 50, 43);

        assertThat(a).containsExactly(b);
        assertThat(a).isNotEqualTo(c);
    }

    @Test
    void percentileCountsTheShareBeatenWithTiesAsHalf() {
        double[] edges = {-2, -1, 0, 1, 2};

        assertThat(RandomBaseline.percentile(0, edges)).isEqualTo(50);
        assertThat(RandomBaseline.percentile(5, edges)).isEqualTo(100);
        assertThat(RandomBaseline.percentile(-5, edges)).isEqualTo(0);
        assertThat(RandomBaseline.median(edges)).isEqualTo(0);
    }

    /** Hourly candles over January–March, the price rising by 1 a day. */
    private static RandomBaseline baseline() {
        int n = DAYS * 24;
        long[] closeMs = new long[n];
        double[] close = new double[n];
        for (int i = 0; i < n; i++) {
            closeMs[i] = FIRST.atStartOfDay(ZoneOffset.UTC).toInstant().plus(Duration.ofHours(i + 1)).toEpochMilli();
            close[i] = 100 + i / 24;
        }
        return new RandomBaseline(closeMs, close);
    }

    private static AccumulationScorer scorer() {
        List<Candle> daily = new ArrayList<>();
        for (int d = 0; d < DAYS; d++) {
            Instant open = FIRST.plusDays(d).atStartOfDay(ZoneOffset.UTC).toInstant();
            daily.add(new Candle(open, open.plus(Duration.ofDays(1)), 100 + d, 100 + d, 100 + d));
        }
        return new AccumulationScorer(new Settings(1000, 4, Duration.ofDays(90)), daily, List.of());
    }
}
