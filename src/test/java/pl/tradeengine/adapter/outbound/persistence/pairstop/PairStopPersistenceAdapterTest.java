package pl.tradeengine.adapter.outbound.persistence.pairstop;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.model.pairstop.PairStop;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Czego fake nie sprawdzi: że zakończony stop zostaje w tabeli, a każda zmiana poziomu ma swój wiersz. */
@DataJpaTest
@Import(PairStopPersistenceAdapter.class)
@ActiveProfiles("test")
class PairStopPersistenceAdapterTest {

    private static final Instant CREATED = Instant.parse("2026-12-19T12:00:00Z");

    @Autowired
    private PairStopPersistenceAdapter adapter;

    @Autowired
    private JpaPairStopRepository stops;

    @Autowired
    private JpaPairStopChangeRepository changes;

    @Test
    void storesTheStopAndItsHistory() {
        PairStop created = adapter.create(new BigDecimal("-10"), "ETH", "BTC", new BigDecimal("2.4"), CREATED);
        adapter.changeLevel(created.id(), new BigDecimal("-10"), new BigDecimal("0.5"), new BigDecimal("30.1"),
                CREATED.plusSeconds(3600));

        assertThat(adapter.findActive()).hasValueSatisfying(stop -> {
            assertThat(stop.id()).isEqualTo(created.id());
            assertThat(stop.level()).isEqualByComparingTo("0.5");
            assertThat(stop.longCoin()).isEqualTo("ETH");
            assertThat(stop.shortCoin()).isEqualTo("BTC");
            assertThat(stop.createdAt()).isEqualTo(CREATED);
        });
        assertThat(changes.findByPairStopIdOrderByIdAsc(created.id())).satisfiesExactly(
                first -> {
                    assertThat(first.getFromLevelUsd()).isNull();
                    assertThat(first.getToLevelUsd()).isEqualByComparingTo("-10");
                    assertThat(first.getPnlUsd()).isEqualByComparingTo("2.4");
                },
                second -> {
                    assertThat(second.getFromLevelUsd()).isEqualByComparingTo("-10");
                    assertThat(second.getToLevelUsd()).isEqualByComparingTo("0.5");
                    assertThat(second.getPnlUsd()).isEqualByComparingTo("30.1");
                });
    }

    @Test
    void aClosedStopStaysAsHistoryButIsNoLongerActive() {
        PairStop created = adapter.create(new BigDecimal("-10"), "ETH", "BTC", BigDecimal.ZERO, CREATED);

        adapter.close(created.id(), PairStopStatus.TRIGGERED, CREATED.plusSeconds(60), new BigDecimal("-10.12"));

        assertThat(adapter.findActive()).isEmpty();
        PairStopEntity row = stops.findById(created.id()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(PairStopStatus.TRIGGERED);
        assertThat(row.getClosedPnlUsd()).isEqualByComparingTo("-10.12");
        assertThat(row.getClosedAt().toInstant()).isEqualTo(CREATED.plusSeconds(60));
    }
}
