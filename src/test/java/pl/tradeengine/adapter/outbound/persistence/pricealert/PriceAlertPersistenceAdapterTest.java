package pl.tradeengine.adapter.outbound.persistence.pricealert;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;
import pl.tradeengine.domain.model.pricealert.StoredPriceAlert;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Czego fake nie sprawdzi: że osiemnaście miejsc po przecinku przechodzi przez kolumnę bez
 * zaokrąglenia, a odpalony alert zostaje w tabeli, tylko przestaje być aktywny.
 */
@DataJpaTest
@Import(PriceAlertPersistenceAdapter.class)
@ActiveProfiles("test")
class PriceAlertPersistenceAdapterTest {

    private static final Instant CREATED = Instant.parse("2026-12-08T12:02:00Z");

    @Autowired
    private PriceAlertPersistenceAdapter adapter;

    @Autowired
    private JpaPriceAlertRepository jpaRepository;

    @Test
    void storesAnActiveAlertWithItsFullPrecision() {
        PriceAlert created = adapter.create(new Symbol("PEPEUSD"), null, new BigDecimal("0.000004100000000001"),
                PriceAlertDirection.BELOW, "pepe", new BigDecimal("0.0000042"), CREATED);

        assertThat(adapter.findActive()).singleElement().satisfies(alert -> {
            assertThat(alert.id()).isEqualTo(created.id());
            assertThat(alert.symbol()).isEqualTo(new Symbol("PEPEUSD"));
            assertThat(alert.target()).isEqualByComparingTo("0.000004100000000001");
            assertThat(alert.direction()).isEqualTo(PriceAlertDirection.BELOW);
            assertThat(alert.note()).isEqualTo("pepe");
            assertThat(alert.referencePrice()).isEqualByComparingTo("0.0000042");
            assertThat(alert.createdAt()).isEqualTo(CREATED);
        });
    }

    @Test
    void aTriggeredAlertStaysAsHistoryButIsNoLongerActive() {
        PriceAlert first = adapter.create(new Symbol("BTCUSD"), null, new BigDecimal("45123"), PriceAlertDirection.BELOW,
                "", new BigDecimal("46870"), CREATED);
        PriceAlert second = adapter.create(new Symbol("BTCUSD"), null, new BigDecimal("50000"), PriceAlertDirection.ABOVE,
                "", new BigDecimal("46870"), CREATED);

        adapter.markTriggered(first.id(), CREATED.plusSeconds(60), new BigDecimal("45098.5"));

        assertThat(adapter.findActive()).extracting(PriceAlert::id).containsExactly(second.id());
        PriceAlertEntity row = jpaRepository.findById(first.id()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(PriceAlertStatus.TRIGGERED);
        assertThat(row.getTriggeredAt().toInstant()).isEqualTo(CREATED.plusSeconds(60));
        assertThat(row.getTriggerPrice()).isEqualByComparingTo("45098.5");
    }

    @Test
    void aCancelledAlertStaysAsHistoryButIsNoLongerActive() {
        PriceAlert alert = adapter.create(new Symbol("BTCUSD"), null, new BigDecimal("45123"), PriceAlertDirection.BELOW,
                "", new BigDecimal("46870"), CREATED);

        adapter.markCancelled(alert.id(), CREATED.plusSeconds(30));

        assertThat(adapter.findActive()).isEmpty();
        assertThat(adapter.findById(alert.id())).contains(
                new StoredPriceAlert(alert, PriceAlertStatus.CANCELLED, CREATED.plusSeconds(30)));
    }

    @Test
    void findByIdSaysWhatHappenedToTheAlert() {
        PriceAlert active = adapter.create(new Symbol("BTCUSD"), null, new BigDecimal("45123"), PriceAlertDirection.BELOW,
                "", new BigDecimal("46870"), CREATED);
        PriceAlert triggered = adapter.create(new Symbol("BTCUSD"), null, new BigDecimal("47000"), PriceAlertDirection.ABOVE,
                "", new BigDecimal("46870"), CREATED);
        adapter.markTriggered(triggered.id(), CREATED.plusSeconds(60), new BigDecimal("47001"));

        assertThat(adapter.findById(active.id()))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.status()).isEqualTo(PriceAlertStatus.ACTIVE);
                    assertThat(stored.closedAt()).isNull();
                });
        assertThat(adapter.findById(triggered.id()))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.status()).isEqualTo(PriceAlertStatus.TRIGGERED);
                    assertThat(stored.closedAt()).isEqualTo(CREATED.plusSeconds(60));
                });
        assertThat(adapter.findById(999_999L)).isEmpty();
    }

    @Test
    void activeAlertsComeInTheOrderTheyWereSet() {
        PriceAlert a = adapter.create(new Symbol("ETHUSD"), null, BigDecimal.TEN, PriceAlertDirection.ABOVE, "", BigDecimal.ONE,
                CREATED);
        PriceAlert b = adapter.create(new Symbol("BTCUSD"), null, BigDecimal.TEN, PriceAlertDirection.ABOVE, "", BigDecimal.ONE,
                CREATED);

        assertThat(adapter.findActive()).extracting(PriceAlert::id).containsExactly(a.id(), b.id());
    }

    @Test
    void aRatioAlertKeepsItsSecondMarket_aPriceAlertHasNone() {
        adapter.create(new Symbol("TAOBUSD"), new Symbol("BTCUSD"), new BigDecimal("0.0035"),
                PriceAlertDirection.BELOW, "", new BigDecimal("0.004"), CREATED);
        adapter.create(new Symbol("TAOBUSD"), null, new BigDecimal("190"), PriceAlertDirection.BELOW, "",
                new BigDecimal("200"), CREATED);

        assertThat(adapter.findActive()).extracting(PriceAlert::quote).containsExactly(new Symbol("BTCUSD"), null);
    }
}
