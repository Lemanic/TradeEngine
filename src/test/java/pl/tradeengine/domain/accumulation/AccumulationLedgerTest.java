package pl.tradeengine.domain.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.accumulation.AccumulationLedger.Fill;
import pl.tradeengine.domain.accumulation.AccumulationLedger.Settings;
import pl.tradeengine.domain.accumulation.AccumulationLedger.State;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class AccumulationLedgerTest {

    private static final Instant T = Instant.parse("2026-12-12T10:00:00Z");
    private static final Settings RULES = new Settings(1000, 0.20, 2.0, 0.50);

    @Test
    void aBuySpendsTheShareOfCurrentEquity() {
        AccumulationLedger ledger = new AccumulationLedger(RULES, State.start(1000, T));

        Fill first = ledger.buy(100, T);
        Fill second = ledger.buy(50, T);   // equity now 800 + 2 × 50 = 900

        assertThat(first.usd()).isCloseTo(200, within(1e-9));
        assertThat(first.btc()).isCloseTo(2, within(1e-9));
        assertThat(second.usd()).isCloseTo(180, within(1e-9));
        assertThat(ledger.state().buys()).isEqualTo(2);
    }

    @Test
    void buysBorrowPastTheCashUpToTheCapAndThenAreSkipped() {
        AccumulationLedger ledger = new AccumulationLedger(new Settings(1000, 0.80, 2.0, 0.5), State.start(1000, T));

        ledger.buy(100, T);                 // 800
        ledger.buy(100, T);                 // 800 more: position 1600, loan 600
        Fill third = ledger.buy(100, T);    // room 400 only
        Fill fourth = ledger.buy(100, T);   // the cap is full

        assertThat(third.usd()).isCloseTo(400, within(1e-9));
        assertThat(third.after().loan()).isCloseTo(1000, within(1e-9));
        assertThat(third.after().exposure()).isCloseTo(2.0, within(1e-9));
        assertThat(fourth.done()).isFalse();
        assertThat(fourth.reason()).contains("2.0x");
    }

    @Test
    void aSaleSellsEverythingAboveTheCoreAndRepaysTheLoan() {
        AccumulationLedger ledger = new AccumulationLedger(new Settings(1000, 1.0, 2.0, 0.5), State.start(1000, T));
        ledger.buy(100, T);   // 10 BTC
        ledger.buy(100, T);   // 20 BTC, loan 1000

        Fill sale = ledger.sell(110, T);

        assertThat(sale.btc()).isCloseTo(10, within(1e-9));
        assertThat(sale.usd()).isCloseTo(1100, within(1e-9));
        assertThat(sale.after().loan()).isCloseTo(0, within(1e-9));
        assertThat(sale.after().cash()).isCloseTo(100, within(1e-9));
        assertThat(sale.after().coreBtc()).isCloseTo(10, within(1e-9));
        assertThat(sale.after().equity()).isCloseTo(100 + 10 * 110, within(1e-9));
        assertThat(sale.after().returnPct()).isCloseTo(20, within(1e-9));
    }

    @Test
    void aSecondSaleWithoutNewBuysHasNothingToSell() {
        AccumulationLedger ledger = new AccumulationLedger(RULES, State.start(1000, T));
        ledger.buy(100, T);
        ledger.sell(120, T);

        Fill again = ledger.sell(130, T);

        assertThat(again.done()).isFalse();
        assertThat(again.reason()).isEqualTo("nic ponad core");
        assertThat(ledger.state().sells()).isEqualTo(1);
    }

    @Test
    void theCoreGrowsWithEveryBuyIncludingOnesAfterASale() {
        AccumulationLedger ledger = new AccumulationLedger(new Settings(1000, 0.5, 1.0, 0.5), State.start(1000, T));
        ledger.buy(100, T);          // 5 BTC, core 2.5
        ledger.sell(100, T);         // 2.5 left
        ledger.buy(100, T);          // equity 1000 → 500 → 5 BTC more, 7.5 held, 10 bought, core 5

        assertThat(ledger.snapshot(100).coreBtc()).isCloseTo(5, within(1e-9));
        assertThat(ledger.sell(100, T).btc()).isCloseTo(2.5, within(1e-9));
    }
}
