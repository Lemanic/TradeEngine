package pl.tradeengine.domain.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.accumulation.AccumulationLedger.Fill;
import pl.tradeengine.domain.accumulation.AccumulationLedger.SellMode;
import pl.tradeengine.domain.accumulation.AccumulationLedger.Settings;
import pl.tradeengine.domain.accumulation.AccumulationLedger.State;
import pl.tradeengine.domain.accumulation.AccumulationLedger.TopUp;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The floor budget ledger. The path test replays the price path of {@code scripts/accumulation/topup_scenarios.py}
 * (50k → 20k in 2.5% steps, 3.5 months, 500 USD + 500 at 35k) — the numbers the 2x / 3x decision in
 * {@code docs/momentum-accumulation-research.md} 3.10 was made on.
 */
class AccumulationLedgerTest {

    private static final Instant T0 = Instant.parse("2026-12-12T00:00:00Z");
    private static final double APR = 0.1095;

    @Test
    void onTheModelsPathTwoXEndsWhereThePythonModelEnds() {
        AccumulationLedger ledger = walk(2.0, 20_000);

        // topup_scenarios.py, „budżet do dna 20k −50%, limit 2x, dopłata”, dno 20k: 0.06160 BTC, likwidacja 11 026,
        // 561 USD na dnie. The reserve for funding differs (fixed days here, levels left there), hence the tolerance.
        assertThat(ledger.state().btc()).isCloseTo(0.0616, within(0.0616 * 0.03));
        assertThat(ledger.liquidationPrice()).isCloseTo(11_026, within(11_026 * 0.03));
        assertThat(ledger.snapshot(20_000).equity()).isCloseTo(561, within(561 * 0.03));
        assertThat(ledger.state().deposited()).isEqualTo(1000);
    }

    @Test
    void threeXBuysMoreNearTheFloorAndMovesLiquidationUp() {
        AccumulationLedger ledger = walk(3.0, 20_000);

        // the same script at 3x: 0.08496 BTC, likwidacja 13 920
        assertThat(ledger.state().btc()).isCloseTo(0.085, within(0.085 * 0.03));
        assertThat(ledger.liquidationPrice()).isCloseTo(13_920, within(13_920 * 0.03));
    }

    @Test
    void buysGrowTowardsTheFloorAndAreCutToTheCap() {
        AccumulationLedger ledger = new AccumulationLedger(settings(2.0, List.of()), State.start(500, T0));
        List<Fill> fills = new ArrayList<>();
        for (double p : levels(50_000, 21_000)) {
            fills.add(ledger.buy(p, T0));
        }

        List<Fill> done = fills.stream().filter(Fill::done).toList();
        assertThat(done.getFirst().usd()).isLessThan(done.get(done.size() / 2).usd());
        assertThat(done).anyMatch(Fill::capped);
        assertThat(done).allSatisfy(f -> assertThat(f.after().leverage()).isLessThanOrEqualTo(2.0 + 1e-9));
    }

    @Test
    void aSignalPaysForEveryLevelPassedSinceTheLastBuy() {
        // one signal after a fall over many levels buys what a signal at every level would have bought (roughly)
        AccumulationLedger stepByStep = new AccumulationLedger(settings(10, List.of()), State.start(500, T0));
        List<Double> path = levels(50_000, 40_000);
        path.forEach(p -> stepByStep.buy(p, T0));
        AccumulationLedger twoSignals = new AccumulationLedger(settings(10, List.of()), State.start(500, T0));
        twoSignals.buy(50_000, T0);
        twoSignals.buy(path.getLast(), T0);

        double usdStepByStep = stepByStep.state().spentUsd();
        double usdTwoSignals = twoSignals.state().spentUsd();
        assertThat(usdTwoSignals).isCloseTo(usdStepByStep, within(usdStepByStep * 0.10));
    }

    @Test
    void aBuyBelowTheMinimumIsSkippedAndItsLevelsGoToTheNextSignal() {
        AccumulationLedger ledger = new AccumulationLedger(settings(2.0, List.of()), State.start(500, T0));
        ledger.buy(50_000, T0);
        double before = ledger.state().spentUsd();

        Fill tiny = ledger.buy(49_900, T0);   // a fifth of a level
        Fill later = ledger.buy(47_000, T0);

        assertThat(tiny.done()).isFalse();
        assertThat(tiny.reason()).contains("poniżej minimum 10 USD");
        assertThat(later.done()).isTrue();
        assertThat(ledger.state().spentUsd() - before).isEqualTo(later.usd());
        assertThat(ledger.state().refPrice()).isEqualTo(47_000);
    }

    @Test
    void nothingIsBoughtAtOrBelowTheFloorNorAboveTheLastBuy() {
        AccumulationLedger ledger = new AccumulationLedger(settings(2.0, List.of()), State.start(500, T0));
        ledger.buy(30_000, T0);

        assertThat(ledger.buy(31_000, T0).reason()).contains("nie niżej niż ostatni zakup");
        assertThat(ledger.buy(20_000, T0).reason()).contains("na dnie");
    }

    @Test
    void aSaleRepaysTheLoanAndKeepsEveryBtcBoughtWithOwnMoney() {
        AccumulationLedger ledger = walk(2.0, 20_000);
        double btcBefore = ledger.state().btc();
        double loan = -ledger.state().cash();
        assertThat(loan).isPositive();

        Fill sale = ledger.sell(26_000, T0);

        assertThat(sale.done()).isTrue();
        assertThat(sale.usd()).isCloseTo(loan, within(1e-6));
        assertThat(ledger.state().cash()).isCloseTo(0, within(1e-6));
        assertThat(ledger.state().btc()).isCloseTo(btcBefore - loan / 26_000, within(1e-12));
        assertThat(ledger.liquidationPrice()).isZero();
        assertThat(sale.after().leverage()).isCloseTo(1.0, within(1e-9));
        assertThat(ledger.sell(27_000, T0).reason()).isEqualTo("brak pożyczki do spłaty");
    }

    @Test
    void holdModeNeverSells() {
        Settings hold = new Settings(500, 20_000, 0.5, 2.0, 2.5, APR, 30, 0.0125, 10, List.of(), SellMode.HOLD);
        AccumulationLedger ledger = new AccumulationLedger(hold, State.start(500, T0));
        levels(50_000, 21_000).forEach(p -> ledger.buy(p, T0));

        assertThat(ledger.sell(30_000, T0).reason()).contains("tryb trzymania");
    }

    @Test
    void topUpsComeOnceEachInPriceOrderEvenWhenOnePricePassesSeveral() {
        AccumulationLedger ledger = new AccumulationLedger(
                settings(2.0, List.of(new TopUp(30_000, 200), new TopUp(35_000, 500))), State.start(500, T0));

        assertThat(ledger.topUp(36_000)).isEmpty();
        assertThat(ledger.topUp(29_000)).contains(new TopUp(35_000, 500));
        assertThat(ledger.topUp(29_000)).contains(new TopUp(30_000, 200));
        assertThat(ledger.topUp(10_000)).isEmpty();
        assertThat(ledger.state().deposited()).isEqualTo(1200);
        assertThat(ledger.state().cash()).isEqualTo(1200);
    }

    @Test
    void fundingIsChargedOnTheWholePosition() {
        AccumulationLedger ledger = new AccumulationLedger(settings(2.0, List.of()), State.start(500, T0));
        levels(50_000, 25_000).forEach(p -> ledger.buy(p, T0));
        double position = ledger.state().btc() * 25_000;
        double cash = ledger.state().cash();

        double paid = ledger.accrueFunding(25_000, Duration.ofDays(365));

        assertThat(paid).isCloseTo(position * APR, within(1e-9));
        assertThat(ledger.state().cash()).isCloseTo(cash - paid, within(1e-9));
        assertThat(ledger.state().fundingPaid()).isCloseTo(paid, within(1e-9));
    }

    @Test
    void liquidationZeroesTheAccountAndStopsEverything() {
        AccumulationLedger ledger = walk(3.0, 20_000);
        double liq = ledger.liquidationPrice();

        assertThat(ledger.liquidateIfBelow(liq * 1.01, T0)).isEmpty();
        assertThat(ledger.liquidateIfBelow(liq * 0.99, T0)).hasValueSatisfying(before ->
                assertThat(before.equity()).isCloseTo(0.0125 * before.positionUsd(), within(1e-6)));

        assertThat(ledger.state().liquidated()).isTrue();
        assertThat(ledger.snapshot(10_000).equity()).isZero();
        assertThat(ledger.buy(19_000, T0).reason()).isEqualTo("konto zlikwidowane");
        assertThat(ledger.topUp(1)).isEmpty();
    }

    // ── fixtures ──

    /** The path of topup_scenarios.py: a buy at every level, funding between levels, +500 USD right after 35k. */
    private static AccumulationLedger walk(double maxLeverage, double bottom) {
        AccumulationLedger ledger = new AccumulationLedger(settings(maxLeverage, List.of(new TopUp(35_000, 500))),
                State.start(500, T0));
        List<Double> path = new ArrayList<>(levels(50_000, 35_000));
        List<Double> second = levels(35_000, bottom);
        path.addAll(second.subList(1, second.size()));
        Duration perStep = Duration.ofSeconds(Math.round(3.5 * 30.4 * 86_400 / (levels(50_000, 20_000).size() - 1)));
        boolean first = true;
        for (double p : path) {
            if (!first) {
                ledger.accrueFunding(p, perStep);
            }
            first = false;
            ledger.buy(p, T0);
            if (p == 35_000) {
                ledger.topUp(p);
            }
        }
        return ledger;
    }

    private static Settings settings(double maxLeverage, List<TopUp> topUps) {
        return new Settings(500, 20_000, 0.5, maxLeverage, 2.5, APR, 30, 0.0125, 10, topUps, SellMode.REPAY_LOAN);
    }

    /** From {@code top} down by 2.5% while above {@code bottom}, then {@code bottom} itself. */
    private static List<Double> levels(double top, double bottom) {
        List<Double> out = new ArrayList<>();
        for (double p = top; p > bottom * 1.0001; p *= 0.975) {
            out.add(p);
        }
        out.add(bottom);
        return out;
    }
}
