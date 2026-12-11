package pl.tradeengine.backtest.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Candle;
import pl.tradeengine.backtest.accumulation.AccumulationScorer.Signal;
import pl.tradeengine.backtest.accumulation.CompoundingSimulator.Outcome;
import pl.tradeengine.backtest.accumulation.CompoundingSimulator.Settings;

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

class CompoundingSimulatorTest {

    private static final YearMonth JAN = YearMonth.of(2026, 1);

    @Test
    void eachBuySpendsAShareOfTheCashLeft() {
        CompoundingSimulator sim = sim(0.25, 0.5, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100), signal(6, 100)), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.trading().cash()).isCloseTo(1000 * 0.75 * 0.75, within(1e-9));
        assertThat(o.trading().btc()).isCloseTo((250 + 187.5) / 100, within(1e-12));
        assertThat(o.buys()).isEqualTo(2);
    }

    @Test
    void saleProceedsCompoundIntoTheNextBuy() {
        // All in at 100 (10 BTC), half sold at 200 (5 BTC → 1000 USD), all of it back in at 100 (10 BTC): 15 BTC.
        CompoundingSimulator sim = sim(1.0, 0.5, d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100), signal(20, 100)), List.of(signal(10, 200)), JAN, JAN.plusMonths(1));

        assertThat(o.trading().btc()).isCloseTo(15, within(1e-9));
        assertThat(o.trading().equity()).isCloseTo(1500, within(1e-9));
        assertThat(o.buyingOnly().equity()).isCloseTo(1000, within(1e-9));
        assertThat(o.sells()).isEqualTo(1);
    }

    @Test
    void buyAndHoldBuysEverythingAtTheFirstClose() {
        CompoundingSimulator sim = sim(0.25, 0.5, d -> d.getDayOfMonth() == 1 ? 100.0 : 200.0);

        Outcome o = sim.run(List.of(), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.buyAndHold().equity()).isCloseTo(2000, within(1e-9));
        assertThat(o.trading().equity()).isCloseTo(1000, within(1e-9));
    }

    @Test
    void theDrawdownIsTheDeepestFallFromAPeakAtDailyCloses() {
        // Hold: 1000 at 100 → peak 1500 at 150 → trough 750 at 75: −50%.
        CompoundingSimulator sim = sim(0.25, 0.5, d -> switch (d.getDayOfMonth()) {
            case 10 -> 150.0;
            case 20 -> 75.0;
            default -> 100.0;
        });

        Outcome o = sim.run(List.of(), List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.buyAndHold().maxDrawdownPct()).isCloseTo(-50, within(1e-9));
        assertThat(o.trading().maxDrawdownPct()).isCloseTo(0, within(1e-9));
    }

    @Test
    void aLadderSizesEachBuyByItsNumberInTheCycleAndSkipsThePastTheEnd() {
        CompoundingSimulator sim = sim(new Settings(1000, 0.25, 0, 0, new double[]{0.10, 0.25, 0.50}), d -> 100.0);
        List<CompoundingSimulator.NumberedSignal> buys = List.of(
                new CompoundingSimulator.NumberedSignal(signal(5, 100), 1),
                new CompoundingSimulator.NumberedSignal(signal(6, 100), 2),
                new CompoundingSimulator.NumberedSignal(signal(7, 100), 3),
                new CompoundingSimulator.NumberedSignal(signal(8, 100), 4));

        Outcome o = sim.runNumbered(buys, List.of(), JAN, JAN.plusMonths(1));

        assertThat(o.trading().cash()).isCloseTo(1000 * 0.90 * 0.75 * 0.50, within(1e-9));
        assertThat(o.buys()).isEqualTo(3);
    }

    @Test
    void theRunnerIsNeverSoldInTheCompoundingPotEither() {
        // All in at 100 (10 BTC), core 70%: a full sale sells the 3 BTC above it, never more.
        CompoundingSimulator sim = sim(new Settings(1000, 1.0, 1.0, 0.7, null), d -> 100.0);

        Outcome o = sim.run(List.of(signal(5, 100)), List.of(signal(10, 200), signal(15, 200)), JAN, JAN.plusMonths(1));

        assertThat(o.trading().btc()).isCloseTo(7, within(1e-9));
        assertThat(o.trading().cash()).isCloseTo(600, within(1e-9));
    }

    private static CompoundingSimulator sim(double buyFraction, double sellFraction, Function<LocalDate, Double> price) {
        return sim(new Settings(1000, buyFraction, sellFraction), price);
    }

    private static CompoundingSimulator sim(Settings settings, Function<LocalDate, Double> price) {
        List<Candle> daily = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2026, 1, 1); d.isBefore(LocalDate.of(2026, 3, 1)); d = d.plusDays(1)) {
            double p = price.apply(d);
            Instant open = d.atStartOfDay(ZoneOffset.UTC).toInstant();
            daily.add(new Candle(open, open.plus(Duration.ofDays(1)), p, p, p));
        }
        return new CompoundingSimulator(settings, daily);
    }

    private static Signal signal(int day, double price) {
        return new Signal(JAN.atDay(day).atTime(12, 0).toInstant(ZoneOffset.UTC), price);
    }
}
