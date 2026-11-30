package pl.tradeengine.adapter.outbound.persistence.candle;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * To, czego fake nie sprawdzi: unikalnosc w bazie (druga ta sama dywergencja nie dubluje sie),
 * WYLACZNA granica okna (jak w DivergencePersistenceAdapter — inaczej strategia w cieniu liczylaby
 * pare inaczej niz na danych z TV) i wierny odczyt wszystkich pol.
 */
@DataJpaTest
@Import(ShadowDivergencePersistenceAdapter.class)
@ActiveProfiles("test")
class ShadowDivergencePersistenceAdapterTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant CLOSE = Instant.parse("2026-11-28T16:00:00Z");

    @Autowired
    private ShadowDivergencePersistenceAdapter adapter;

    @Autowired
    private JpaShadowDivergenceRepository jpaRepository;

    @Autowired
    private EntityManager entityManager;

    private static ShadowDivergence divergence(Timeframe tf, Direction direction, Instant close) {
        return new ShadowDivergence(null, BTC, tf, direction, close, close.minusSeconds(2 * 3600),
                -31.25, -52.5, 59123.5, 59401.0, CLOSE.plusSeconds(5));
    }

    private void clear() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void savesEveryFieldAndGivesBackAnId() {
        ShadowDivergence saved = adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE));
        clear();

        ShadowDivergence read = adapter.findByDirectionSince(BTC, Timeframe.H1, Direction.LONG, CLOSE.minusSeconds(1)).get(0);
        assertThat(saved.id()).isNotNull();
        assertThat(read).isEqualTo(saved);
        assertThat(read.oscPivot()).isEqualTo(-31.25);
        assertThat(read.pricePrevious()).isEqualTo(59401.0);
        assertThat(read.pivotOpenTime()).isEqualTo(CLOSE.minusSeconds(7200));
    }

    @Test
    void theSameDivergenceTwiceStaysOneRow() {
        ShadowDivergence first = adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE));
        clear();
        ShadowDivergence second = adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE));
        clear();

        assertThat(jpaRepository.count()).isEqualTo(1);
        assertThat(second.id()).isEqualTo(first.id());
    }

    @Test
    void theOppositeDirectionOnTheSameCandleIsADifferentRow() {
        adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE));
        adapter.save(divergence(Timeframe.H1, Direction.SHORT, CLOSE));
        clear();

        assertThat(jpaRepository.count()).isEqualTo(2);
    }

    @Test
    void theWindowIsExclusiveOfItsStart_andFiltersByMarketTimeframeAndDirection() {
        adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE.minusSeconds(3600)));
        adapter.save(divergence(Timeframe.H1, Direction.LONG, CLOSE));
        adapter.save(divergence(Timeframe.H1, Direction.SHORT, CLOSE.plusSeconds(3600)));
        adapter.save(divergence(Timeframe.H4, Direction.LONG, CLOSE));
        adapter.save(new ShadowDivergence(null, new Symbol("ETHUSD"), Timeframe.H1, Direction.LONG, CLOSE,
                CLOSE.minusSeconds(7200), 0, 0, 0, 0, CLOSE));
        clear();

        assertThat(adapter.findByDirectionSince(BTC, Timeframe.H1, Direction.LONG, CLOSE.minusSeconds(3600)))
                .extracting(ShadowDivergence::candleCloseTime)
                .containsExactly(CLOSE);
    }
}
