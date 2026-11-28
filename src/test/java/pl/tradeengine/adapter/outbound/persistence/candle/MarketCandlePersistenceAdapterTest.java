package pl.tradeengine.adapter.outbound.persistence.candle;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sprawdza to, czego fake nie sprawdzi: ze klucz (symbol, timeframe, open_time) naprawde
 * odsiewa duplikaty, ze ponowny zapis nadpisuje wartosci, ze skala 18 miejsc przenosi cene
 * kPEPE po przeliczeniu na sztuke i ze czyszczenie usuwa tylko jeden interwal.
 */
@DataJpaTest
@Import(MarketCandlePersistenceAdapter.class)
@ActiveProfiles("test")
class MarketCandlePersistenceAdapterTest {

    private static final Symbol BTC = new Symbol("BTCUSDT");
    private static final Symbol PEPE = new Symbol("PEPEUSDT");
    private static final Instant T0 = Instant.parse("2026-11-28T10:00:00Z");

    @Autowired
    private MarketCandlePersistenceAdapter adapter;

    @Autowired
    private JpaMarketCandleRepository jpaRepository;

    @Autowired
    private EntityManager entityManager;

    private static Candle candle(Symbol symbol, Timeframe tf, Instant open, String close) {
        BigDecimal c = new BigDecimal(close);
        return new Candle(symbol, tf, open, c, c, c, c, new BigDecimal("12.5"));
    }

    private static List<Candle> m5(Symbol symbol, Instant from, int count) {
        List<Candle> candles = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            candles.add(candle(symbol, Timeframe.M5, from.plus(Duration.ofMinutes(5L * i)), String.valueOf(100 + i)));
        }
        return candles;
    }

    private void clearPersistenceContext() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void anEmptyTableHasNoLatestOrEarliestCandle() {
        assertThat(adapter.latestOpenTime(BTC, Timeframe.M5)).isEmpty();
        assertThat(adapter.earliestOpenTime(BTC, Timeframe.M5)).isEmpty();
        assertThat(adapter.findFrom(BTC, Timeframe.M5, T0)).isEmpty();
    }

    @Test
    void savesAndReadsBackInTimeOrder() {
        adapter.saveAll(m5(BTC, T0, 3));
        clearPersistenceContext();

        assertThat(adapter.findFrom(BTC, Timeframe.M5, T0))
                .extracting(Candle::openTime)
                .containsExactly(T0, T0.plusSeconds(300), T0.plusSeconds(600));
        assertThat(adapter.latestOpenTime(BTC, Timeframe.M5)).contains(T0.plusSeconds(600));
        assertThat(adapter.earliestOpenTime(BTC, Timeframe.M5)).contains(T0);
    }

    @Test
    void theSameCandleTwiceStaysOneRow_andTheSecondWriteWins() {
        adapter.saveAll(List.of(candle(BTC, Timeframe.H1, T0, "100")));
        clearPersistenceContext();
        adapter.saveAll(List.of(candle(BTC, Timeframe.H1, T0, "101")));
        clearPersistenceContext();

        assertThat(jpaRepository.count()).isEqualTo(1);
        assertThat(adapter.findFrom(BTC, Timeframe.H1, T0)).singleElement()
                .satisfies(c -> assertThat(c.close()).isEqualByComparingTo("101"));
    }

    @Test
    void aDuplicateInsideOneBatchIsWrittenOnce() {
        adapter.saveAll(List.of(candle(BTC, Timeframe.H1, T0, "100"), candle(BTC, Timeframe.H1, T0, "102")));
        clearPersistenceContext();

        assertThat(jpaRepository.count()).isEqualTo(1);
        assertThat(adapter.findFrom(BTC, Timeframe.H1, T0).get(0).close()).isEqualByComparingTo("102");
    }

    @Test
    void anOverlappingBatchUpdatesTheOldAndInsertsTheNew() {
        // Tak wyglada uzupelnianie dziury: czesc swiec juz jest, czesc dochodzi.
        adapter.saveAll(m5(BTC, T0, 4));
        clearPersistenceContext();
        adapter.saveAll(m5(BTC, T0.plusSeconds(600), 4));
        clearPersistenceContext();

        assertThat(jpaRepository.count()).isEqualTo(6);
    }

    @Test
    void keepsSymbolsAndTimeframesApart() {
        adapter.saveAll(List.of(
                candle(BTC, Timeframe.M5, T0, "100"),
                candle(BTC, Timeframe.H1, T0, "100"),
                candle(PEPE, Timeframe.M5, T0, "0.000004")));
        clearPersistenceContext();

        assertThat(jpaRepository.count()).isEqualTo(3);
        assertThat(adapter.findFrom(BTC, Timeframe.M5, T0)).hasSize(1);
        assertThat(adapter.findFrom(PEPE, Timeframe.H1, T0)).isEmpty();
    }

    @Test
    void keepsEighteenDecimalPlaces_forAPricePerSingleToken() {
        // kPEPE z HL po przeliczeniu na sztuke: 0.004123 / 1000.
        adapter.saveAll(List.of(candle(PEPE, Timeframe.M5, T0, "0.000004123")));
        clearPersistenceContext();

        assertThat(adapter.findFrom(PEPE, Timeframe.M5, T0).get(0).close()).isEqualByComparingTo("0.000004123");
    }

    @Test
    void findFromIsInclusiveOfItsBound() {
        adapter.saveAll(m5(BTC, T0, 3));
        clearPersistenceContext();

        assertThat(adapter.findFrom(BTC, Timeframe.M5, T0.plusSeconds(300)))
                .extracting(Candle::openTime)
                .containsExactly(T0.plusSeconds(300), T0.plusSeconds(600));
    }

    @Test
    void retentionDeletesOnlyTheGivenTimeframe_andOnlyBeforeTheCutoff() {
        adapter.saveAll(m5(BTC, T0, 3));
        adapter.saveAll(List.of(candle(BTC, Timeframe.H1, T0, "100")));
        clearPersistenceContext();

        int deleted = adapter.deleteOlderThan(Timeframe.M5, T0.plusSeconds(300));
        clearPersistenceContext();

        assertThat(deleted).isEqualTo(1);
        assertThat(adapter.earliestOpenTime(BTC, Timeframe.M5)).contains(T0.plusSeconds(300));
        assertThat(adapter.findFrom(BTC, Timeframe.H1, T0)).hasSize(1);
    }
}
