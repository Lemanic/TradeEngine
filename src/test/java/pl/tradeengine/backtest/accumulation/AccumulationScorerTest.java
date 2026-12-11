package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Score;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Settings;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class AccumulationScorerTest {

    private static final double BUDGET = 3000;
    private static final YearMonth JAN = YearMonth.of(2026, 1);

    @Test
    void aFlatMarketGivesNoEdgeWhateverTheSignals() {
        AccumulationScorer scorer = scorer(1, d -> 100.0);

        Score s = scorer.score(List.of(signal(JAN.atDay(10), 100), signal(JAN.atDay(20), 100)), JAN, JAN.plusMonths(3));

        assertThat(s.edgePct()).isCloseTo(0, within(1e-9));
        assertThat(s.avgPrice()).isCloseTo(100, within(1e-9));
        assertThat(s.dcaAvgPrice()).isCloseTo(100, within(1e-9));
    }

    @Test
    void dcaAgainstItselfHasNoEdge() {
        // A signal on every daily close with one packet per day is DCA itself.
        AccumulationScorer scorer = scorer(31, d -> 100.0 + d.getDayOfMonth());
        List<Signal> everyDay = new ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            everyDay.add(new Signal(close(JAN.atDay(day)), 100.0 + day));
        }

        assertThat(scorer.edgePct(everyDay, JAN, JAN.plusMonths(1))).isCloseTo(0, within(1e-9));
    }

    @Test
    void buyingTheOnlyDipBeatsDca() {
        // 31 days at 100 except the 15th at 50; one packet = the whole month's budget, spent on the dip.
        AccumulationScorer scorer = scorer(1, d -> d.getDayOfMonth() == 15 ? 50.0 : 100.0);

        Score s = scorer.score(List.of(signal(JAN.atDay(15), 50)), JAN, JAN.plusMonths(1));

        double dcaAvg = 31.0 / (30.0 / 100 + 1.0 / 50);   // equal USD per day
        assertThat(s.avgPrice()).isCloseTo(50, within(1e-9));
        assertThat(s.dcaAvgPrice()).isCloseTo(dcaAvg, within(1e-9));
        assertThat(s.edgePct()).isCloseTo((dcaAvg / 50 - 1) * 100, within(1e-9));
        assertThat(s.sweptPct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void moneyOlderThanTheSweepAgeIsBoughtAtThatDaysClose() {
        // No signals at all. January's money turns 90 days old at the close of 31 March (= 1 April 00:00)
        // and is bought there at 200; February–April money is still waiting when the period ends and is
        // bought at the last close, 100.
        AccumulationScorer scorer = scorer(1, d -> d.equals(LocalDate.of(2026, 3, 31)) ? 200.0 : 100.0);

        Score s = scorer.score(List.of(), JAN, JAN.plusMonths(4));

        assertThat(s.sweptPct()).isCloseTo(100, within(1e-9));
        assertThat(s.avgPrice()).isCloseTo(4 * BUDGET / (BUDGET / 200 + 3 * BUDGET / 100), within(1e-9));
    }

    @Test
    void aSignalWithNoCashLeftIsCountedAsMissed() {
        AccumulationScorer scorer = scorer(1, d -> 100.0);

        Score s = scorer.score(List.of(signal(JAN.atDay(5), 100), signal(JAN.atDay(6), 100)), JAN, JAN.plusMonths(1));

        assertThat(s.signals()).isEqualTo(2);
        assertThat(s.missedSignals()).isEqualTo(1);
    }

    @Test
    void unspentMoneyCarriesIntoTheNextMonth() {
        // Four packets a month, one January signal; the February signals can spend January's leftover.
        AccumulationScorer scorer = scorer(4, d -> 100.0);
        List<Signal> signals = new ArrayList<>(List.of(signal(JAN.atDay(5), 100)));
        for (int day = 2; day <= 8; day++) {
            signals.add(signal(JAN.plusMonths(1).atDay(day), 100));
        }

        Score s = scorer.score(signals, JAN, JAN.plusMonths(2));

        assertThat(s.missedSignals()).isZero();
        assertThat(s.sweptPct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void signalsOutsideThePeriodAreIgnored() {
        AccumulationScorer scorer = scorer(1, d -> d.getMonthValue() == 3 ? 10.0 : 100.0);

        Score s = scorer.score(List.of(signal(LocalDate.of(2026, 3, 10), 10)), JAN, JAN.plusMonths(2));

        assertThat(s.signals()).isZero();
        assertThat(s.edgePct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void reportsTheEdgeYearByYear() {
        AccumulationScorer scorer = scorer(1, d -> d.getYear() == 2026 && d.getDayOfMonth() == 15 ? 50.0 : 100.0);
        YearMonth dec = YearMonth.of(2025, 12);

        Score s = scorer.score(List.of(signal(dec.atDay(15), 100), signal(JAN.atDay(15), 50)), dec, JAN.plusMonths(1));

        assertThat(s.edgePctByYear()).containsOnlyKeys(2025, 2026);
        assertThat(s.edgePctByYear().get(2025)).isCloseTo(0, within(1e-9));
        assertThat(s.edgePctByYear().get(2026)).isPositive();
    }

    @Test
    void theLastDailyCloseOfAYearCountsInThatYear() {
        // The close of 31 December is at 1 January 00:00 — it must not open a year of its own.
        AccumulationScorer scorer = scorer(1, d -> 100.0);
        YearMonth dec = YearMonth.of(2025, 12);

        Score s = scorer.score(List.of(), dec, dec.plusMonths(1));

        assertThat(s.edgePctByYear()).containsOnlyKeys(2025);
    }

    @Test
    void aBuyAtTheBottomOfTheNextWeeksIsAtPositionZero() {
        // Rising market: each day 1 higher. Buying at a price below everything that follows is the bottom.
        AccumulationScorer scorer = scorer(1, d -> 100.0 + d.getDayOfYear());

        Score s = scorer.score(List.of(signal(JAN.atDay(10), 100)), JAN, JAN.plusMonths(1));

        assertThat(s.position7Pct()).isCloseTo(0, within(1e-9));
        assertThat(s.position30Pct()).isCloseTo(0, within(1e-9));
        assertThat(s.drawdown30Pct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void aBuyAtTheTopOfTheNextWeeksIsAtPositionHundredWithItsDrawdown() {
        // Falling market: each day 1 lower, from 400. Buying at 500 is above everything that follows.
        AccumulationScorer scorer = scorer(1, d -> 400.0 - d.getDayOfYear());

        Score s = scorer.score(List.of(signal(JAN.atDay(10), 500)), JAN, JAN.plusMonths(1));

        assertThat(s.position7Pct()).isCloseTo(100, within(1e-9));
        assertThat(s.drawdown30Pct()).isCloseTo((400.0 - 40 - 500) / 500 * 100, within(1e-9));
    }

    @Test
    void excessReturnIsZeroForASignalThatBehavesLikeAnAverageDay() {
        AccumulationScorer scorer = scorer(1, d -> 100.0);

        Score s = scorer.score(List.of(signal(JAN.atDay(10), 100)), JAN, JAN.plusMonths(1));

        assertThat(s.excess7Pct()).isCloseTo(0, within(1e-9));
        assertThat(s.excess30Pct()).isCloseTo(0, within(1e-9));
    }

    // ── fixtures: daily candles and flat hourly candles at the day's price, 2025-11-01 … 2026-12-31 ──

    private static AccumulationScorer scorer(int packetsPerMonth, Function<LocalDate, Double> price) {
        List<Candle> daily = new ArrayList<>();
        List<Candle> hourly = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2025, 11, 1); d.isBefore(LocalDate.of(2027, 1, 1)); d = d.plusDays(1)) {
            double p = price.apply(d);
            Instant open = d.atStartOfDay(ZoneOffset.UTC).toInstant();
            daily.add(new Candle(open, open.plus(Duration.ofDays(1)), p, p, p));
            for (int h = 0; h < 24; h++) {
                Instant ho = open.plus(Duration.ofHours(h));
                hourly.add(new Candle(ho, ho.plus(Duration.ofHours(1)), p, p, p));
            }
        }
        return new AccumulationScorer(new Settings(BUDGET, packetsPerMonth, Duration.ofDays(90)), daily, hourly);
    }

    /** A signal on {@code day} at noon — after that day's open, before its close. */
    private static Signal signal(LocalDate day, double price) {
        return new Signal(day.atTime(12, 0).toInstant(ZoneOffset.UTC), price);
    }

    private static Instant close(LocalDate day) {
        return day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
