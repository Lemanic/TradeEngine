package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.ProfitTakingSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.ProfitTakingSimulator.Settings;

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

class ProfitTakingSimulatorTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);

    @Test
    void withoutSellsItIsExactlyTheAccumulation() {
        ProfitTakingSimulator sim = sim(0.5, 1, d -> 100.0 + d.getDayOfMonth());

        Outcome o = sim.run(List.of(signal(5, 105), signal(20, 120)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.equity()).isCloseTo(o.holdEquity(), within(1e-9));
        assertThat(o.btc()).isCloseTo(o.holdBtc(), within(1e-12));
        assertThat(o.sells()).isZero();
    }

    @Test
    void sellingHighAndBuyingBackLowerEndsWithMoreBitcoin() {
        // Packets of 250 out of 1000. Buy 250 at 100, sell half at 200, buy back 250 + all proceeds at 50,
        // and the 500 left in the budget is bought at the last close, 100.
        ProfitTakingSimulator sim = sim(0.5, 1, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100), signal(20, 50)), List.of(signal(10, 200)), JAN, JAN.plusMonths(1));

        assertThat(o.holdBtc()).isCloseTo(2.5 + 5 + 5, within(1e-9));
        assertThat(o.btc()).isCloseTo(1.25 + 5 + 5 + 5, within(1e-9));
        assertThat(o.cash()).isCloseTo(0, within(1e-9));
        assertThat(o.vsHoldPct()).isCloseTo((16.25 / 12.5 - 1) * 100, within(1e-9));
        assertThat(o.avgSellPrice()).isCloseTo(200, within(1e-9));
        assertThat(o.reinvestedUsd()).isCloseTo(250, within(1e-9));
    }

    @Test
    void sellingBeforeARiseLosesToHolding() {
        // Buy 250 at 100, sell half at 100, the month ends at 200 and the rest of the budget is bought there.
        ProfitTakingSimulator sim = sim(0.5, 1, d -> d.getDayOfMonth() == 31 ? 200.0 : 100.0);

        Outcome o = sim.run(List.of(signal(5, 100)), List.of(signal(10, 100)), JAN, JAN.plusMonths(1));

        assertThat(o.holdEquity()).isCloseTo((2.5 + 3.75) * 200, within(1e-9));
        assertThat(o.equity()).isCloseTo((1.25 + 3.75) * 200 + 125, within(1e-9));
        assertThat(o.vsHoldPct()).isNegative();
    }

    @Test
    void proceedsWaitForTheNextBuyInsteadOfBeingSwept() {
        // Sold in January, no buy signal afterwards: the dollars stay in cash, the budget is swept as usual.
        ProfitTakingSimulator sim = sim(0.5, 1, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100)), List.of(signal(10, 100)), JAN, JAN.plusMonths(5));

        assertThat(o.cash()).isCloseTo(125, within(1e-9));
        assertThat(o.equity()).isCloseTo(o.holdEquity(), within(1e-9));   // flat price: selling neither helps nor hurts
    }

    @Test
    void aSellWithNothingHeldDoesNothing() {
        ProfitTakingSimulator sim = sim(0.5, 1, d -> 100.0);

        Outcome o = sim.run(List.of(), List.of(signal(3, 100)), JAN, JAN.plusMonths(1));

        assertThat(o.sells()).isZero();
        assertThat(o.equity()).isCloseTo(o.holdEquity(), within(1e-9));
    }

    @Test
    void onlyPartOfTheProceedsGoesIntoEachBuy() {
        ProfitTakingSimulator sim = sim(0.5, 0.25, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100), signal(20, 100)), List.of(signal(10, 100)), JAN, JAN.plusMonths(1));

        assertThat(o.reinvestedUsd()).isCloseTo(125 * 0.25, within(1e-9));
        assertThat(o.cash()).isCloseTo(125 * 0.75, within(1e-9));
    }

    @Test
    void theRunnerIsNeverSold() {
        // 2.5 BTC bought, core 60% = 1.5 BTC kept; selling 100% of the rest sells exactly 1 BTC.
        ProfitTakingSimulator sim = sim(1.0, 1, 0.6, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100)), List.of(signal(10, 200), signal(12, 300)), JAN, JAN.plusMonths(1));

        assertThat(o.soldBtc()).isCloseTo(1.0, within(1e-9));
        assertThat(o.sells()).isEqualTo(1);   // the second sale finds nothing above the core
    }

    @Test
    void theRunnerGrowsWithEveryBuyIncludingReinvestedProceeds() {
        // Buy 2.5 BTC, core 50%: sell half of the 1.25 above it (0.625 BTC at 200 = 125 USD). The next buy spends
        // 250 + 125 at 100 = 3.75 BTC, so 6.25 BTC were bought in all and the core is 3.125.
        ProfitTakingSimulator sim = sim(0.5, 1, 0.5, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100), signal(20, 100)), List.of(signal(10, 200), signal(25, 100)),
                JAN, JAN.plusMonths(1));

        double held = 2.5 - 0.625 + 3.75;
        assertThat(o.soldBtc()).isCloseTo(0.625 + (held - 3.125) * 0.5, within(1e-9));
    }

    private static ProfitTakingSimulator sim(double sellFraction, double reinvestShare, Function<LocalDate, Double> price) {
        return sim(sellFraction, reinvestShare, 0, price);
    }

    private static ProfitTakingSimulator sim(double sellFraction, double reinvestShare, double core,
                                             Function<LocalDate, Double> price) {
        List<Candle> daily = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2026, 1, 1); d.isBefore(LocalDate.of(2026, 7, 1)); d = d.plusDays(1)) {
            double p = price.apply(d);
            Instant open = d.atStartOfDay(ZoneOffset.UTC).toInstant();
            daily.add(new Candle(open, open.plus(Duration.ofDays(1)), p, p, p));
        }
        return new ProfitTakingSimulator(new Settings(1000, 4, Duration.ofDays(90), sellFraction, reinvestShare, core), daily);
    }

    /** A signal on day {@code day} of January at noon. */
    private static Signal signal(int day, double price) {
        return new Signal(JAN.atDay(day).atTime(12, 0).toInstant(ZoneOffset.UTC), price);
    }
}
