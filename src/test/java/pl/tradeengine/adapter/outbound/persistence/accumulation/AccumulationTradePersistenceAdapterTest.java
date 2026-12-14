package pl.tradeengine.adapter.outbound.persistence.accumulation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.accumulation.AccumulationTrade;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

/**
 * What a fake does not check: that the column names and types fit the entity, that eighteen decimal places survive,
 * and that a skipped signal is stored with its reason and zero amounts.
 */
@DataJpaTest
@Import(AccumulationTradePersistenceAdapter.class)
@ActiveProfiles("test")
class AccumulationTradePersistenceAdapterTest {

    private static final Instant SIGNAL = Instant.parse("2026-12-12T08:35:00Z");

    @Autowired
    private AccumulationTradePersistenceAdapter adapter;

    @Test
    void storesAnExecutedBuyWithFullPrecision() {
        AccumulationTrade saved = adapter.save(trade(AccumulationTrade.Side.BUY, SIGNAL, true, null,
                "0.002053123456789012", "199.87"));

        assertThat(saved.id()).isNotNull();
        assertThat(adapter.findBySymbol("BTCUSD")).singleElement().satisfies(t -> {
            assertThat(t.id()).isEqualTo(saved.id());
            assertThat(t.variant()).isEqualTo("H8");
            assertThat(t.side()).isEqualTo(AccumulationTrade.Side.BUY);
            assertThat(t.signalTime()).isEqualTo(SIGNAL);
            assertThat(t.cycle()).isEqualTo(14);
            assertThat(t.number()).isEqualTo(2);
            assertThat(t.price()).isEqualByComparingTo("97345.1");
            assertThat(t.executed()).isTrue();
            assertThat(t.skipReason()).isNull();
            assertThat(t.btc()).isEqualByComparingTo("0.002053123456789012");
            assertThat(t.usd()).isEqualByComparingTo("199.87");
            assertThat(t.contextWt1()).isEqualTo(-63.2);
            assertThat(t.cashAfter()).isEqualByComparingTo("-120.5");
            assertThat(t.exposureAfter()).isEqualTo(1.12);
            assertThat(t.recordedAt()).isEqualTo(SIGNAL.plusSeconds(10));
        });
    }

    @Test
    void keepsASkippedSaleWithItsReasonAndReturnsHistoryOldestFirst() {
        adapter.save(trade(AccumulationTrade.Side.SELL, SIGNAL.plusSeconds(600), false, "nic ponad core", "0", "0"));
        adapter.save(trade(AccumulationTrade.Side.BUY, SIGNAL, true, null, "0.002", "200"));
        adapter.save(new AccumulationTrade(null, "ETHUSD", "H4", AccumulationTrade.Side.BUY, SIGNAL, 1, 1, BigDecimal.TEN, true,
                null, BigDecimal.ONE, BigDecimal.TEN, -61, -51, -20, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ONE,
                BigDecimal.ONE, 1, SIGNAL));

        assertThat(adapter.findBySymbol("BTCUSD"))
                .extracting(AccumulationTrade::side, AccumulationTrade::executed, AccumulationTrade::skipReason)
                .containsExactly(tuple(AccumulationTrade.Side.BUY, true, null),
                        tuple(AccumulationTrade.Side.SELL, false, "nic ponad core"));
    }

    private static AccumulationTrade trade(AccumulationTrade.Side side, Instant at, boolean executed, String reason,
                                           String btc, String usd) {
        return new AccumulationTrade(null, "BTCUSD", "H8", side, at, 14, 2, new BigDecimal("97345.1"), executed, reason,
                new BigDecimal(btc), new BigDecimal(usd), -63.2, -55.1, -41.0, new BigDecimal("998.0"),
                new BigDecimal("-120.5"), new BigDecimal("0.0115"), new BigDecimal("0.00575"), 1.12, at.plusSeconds(10));
    }
}
