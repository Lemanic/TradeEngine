package pl.tradeengine.domain.accumulation;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** The arithmetic of {@code backtest/OverlayBacktest}, worked by hand: 1000 USD of core at 100, 1.25x, packets of 25%. */
class OverlayLedgerTest {

    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");
    private static final OverlayLedger.Settings PLAN = new OverlayLedger.Settings(1000, 1.25, 0.25, 5, 0.1095, 0.10, 10);

    private final OverlayLedger ledger = new OverlayLedger(PLAN, OverlayLedger.State.start(1000, 100, T0));

    @Test
    void theStartIsExactlyHodl() {
        OverlayLedger.Snapshot s = ledger.snapshot(120);

        assertThat(s.coreUnits()).isEqualTo(10);
        assertThat(s.units()).isEqualTo(10);
        assertThat(s.loan()).isZero();
        assertThat(s.equity()).isEqualTo(1200);
        assertThat(s.vsHold()).isEqualTo(1);
        assertThat(s.liquidationPrice()).isZero();
        assertThat(s.takeProfitPrice()).isZero();
    }

    @Test
    void aBuyBorrowsAPacketOfEquityButNeverPastTheCap() {
        // at 80: equity 800, packet 200, room 1.25 × 800 − 800 = 200 — exactly the cap
        OverlayLedger.Fill first = ledger.buy(80, T0.plusSeconds(60));

        assertThat(first.done()).isTrue();
        assertThat(first.usd()).isEqualTo(200);
        assertThat(first.units()).isEqualTo(2.5);
        assertThat(first.after().loan()).isEqualTo(200);
        assertThat(first.after().leverage()).isCloseTo(1.25, within(1e-12));

        // at 72: equity 12.5 × 72 − 200 = 700, room 875 − 900 < 0 — full
        OverlayLedger.Fill second = ledger.buy(72, T0.plusSeconds(120));
        assertThat(second.done()).isFalse();
        assertThat(second.reason()).isEqualTo("limit 1.25x pełny");
    }

    @Test
    void aSmallerPacketThanTheRoomIsNotCapped() {
        OverlayLedger wide = new OverlayLedger(new OverlayLedger.Settings(1000, 2.0, 0.25, 5, 0, 0.10, 10),
                OverlayLedger.State.start(1000, 100, T0));

        OverlayLedger.Fill f = wide.buy(80, T0);

        assertThat(f.usd()).isEqualTo(200);   // 25% of 800, room is 800
        assertThat(f.capped()).isFalse();
    }

    @Test
    void aRepaymentSellsOnlyTheLoanAndTheCheapCoinsStay() {
        ledger.buy(80, T0.plusSeconds(60));

        // 200 USD repaid at 100: 2 of the 2.5 borrowed coins sold, half a coin more than HODL stays
        OverlayLedger.Fill f = ledger.repay(100, T0.plusSeconds(120));

        assertThat(f.done()).isTrue();
        assertThat(f.units()).isEqualTo(2);
        assertThat(f.after().units()).isEqualTo(10.5);
        assertThat(f.after().loan()).isZero();
        assertThat(f.after().vsHold()).isEqualTo(1.05);
        assertThat(ledger.state().repays()).isEqualTo(1);
        assertThat(ledger.repay(100, T0.plusSeconds(180)).reason()).isEqualTo("brak pożyczki do spłaty");
    }

    @Test
    void theTakeProfitIsFivePercentOverTheOverlaysAverageAndRepaysThere() {
        ledger.buy(80, T0.plusSeconds(60));
        assertThat(ledger.takeProfitPrice()).isCloseTo(84, within(1e-9));

        assertThat(ledger.takeProfitIfReached(83.99, T0.plusSeconds(120))).isEmpty();
        OverlayLedger.Fill f = ledger.takeProfitIfReached(90, T0.plusSeconds(180)).orElseThrow();

        assertThat(f.price()).isCloseTo(84, within(1e-9));   // filled at the level, not at the high
        assertThat(f.units()).isCloseTo(200 / 84.0, within(1e-12));
        assertThat(ledger.state().units()).isCloseTo(12.5 - 200 / 84.0, within(1e-12));
        assertThat(ledger.state().takeProfits()).isEqualTo(1);
        assertThat(ledger.state().lastChangeAt()).isEqualTo(T0.plusSeconds(180));
        assertThat(ledger.takeProfitPrice()).isZero();
    }

    @Test
    void theAverageCoversEveryBuySinceTheLastRepayment() {
        OverlayLedger wide = new OverlayLedger(new OverlayLedger.Settings(1000, 3.0, 0.25, 10, 0, 0.10, 10),
                OverlayLedger.State.start(1000, 100, T0));
        OverlayLedger.Fill a = wide.buy(80, T0);
        OverlayLedger.Fill b = wide.buy(60, T0);

        double avg = (a.usd() + b.usd()) / (a.units() + b.units());
        assertThat(wide.takeProfitPrice()).isCloseTo(avg * 1.10, within(1e-9));
    }

    @Test
    void fundingGrowsTheLoanAtTheYearlyRate() {
        ledger.buy(80, T0);

        double paid = ledger.accrueFunding(Duration.ofDays(365));

        assertThat(paid).isCloseTo(200 * 0.1095, within(1e-9));
        assertThat(ledger.state().loan()).isCloseTo(200 * 1.1095, within(1e-9));
        assertThat(new OverlayLedger(PLAN, OverlayLedger.State.start(1000, 100, T0)).accrueFunding(Duration.ofDays(1))).isZero();
    }

    @Test
    void liquidationAtTheMaintenanceMarginOfTheWholePosition() {
        ledger.buy(80, T0);
        double liq = 200 / (12.5 * 0.9);
        assertThat(ledger.liquidationPrice()).isCloseTo(liq, within(1e-9));

        assertThat(ledger.liquidateIfBelow(liq + 0.01, T0)).isEmpty();
        assertThat(ledger.liquidateIfBelow(liq - 0.01, T0)).hasValueSatisfying(s -> assertThat(s.price()).isCloseTo(liq, within(1e-9)));
        assertThat(ledger.state().liquidated()).isTrue();
        assertThat(ledger.snapshot(100).equity()).isZero();
        assertThat(ledger.buy(50, T0).reason()).isEqualTo("konto zlikwidowane");
        assertThat(ledger.takeProfitIfReached(1000, T0)).isEmpty();
    }

    @Test
    void withoutATakeProfitOnlyTheSellSignalRepays() {
        OverlayLedger noTp = new OverlayLedger(new OverlayLedger.Settings(1000, 1.25, 0.25, 0, 0, 0.10, 10),
                OverlayLedger.State.start(1000, 100, T0));
        noTp.buy(80, T0);

        assertThat(noTp.takeProfitIfReached(1_000_000, T0)).isEmpty();
    }

    @Test
    void theCoreNeedsARealPrice() {
        assertThatThrownBy(() -> OverlayLedger.State.start(1000, Double.NaN, T0)).isInstanceOf(IllegalArgumentException.class);
    }
}
