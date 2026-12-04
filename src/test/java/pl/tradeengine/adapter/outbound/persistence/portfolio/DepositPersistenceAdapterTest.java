package pl.tradeengine.adapter.outbound.persistence.portfolio;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Waluta jako klucz glowny: drugi zapis nadpisuje sume, a nie dodaje drugiego wiersza. */
@DataJpaTest
@Import(DepositPersistenceAdapter.class)
@ActiveProfiles("test")
class DepositPersistenceAdapterTest {

    private static final Instant FIRST = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant SECOND = Instant.parse("2026-12-04T09:15:00Z");

    @Autowired
    private DepositPersistenceAdapter adapter;

    @Test
    void nothingStoredIsAnEmptyMap() {
        assertThat(adapter.findAll()).isEmpty();
    }

    @Test
    void savingTheSameCurrencyTwiceUpdatesItInPlace() {
        adapter.save(FiatCurrency.PLN, new BigDecimal("30000"), FIRST);
        adapter.save(FiatCurrency.PLN, new BigDecimal("35000.50"), SECOND);

        assertThat(adapter.findAll()).containsOnlyKeys(FiatCurrency.PLN);
        assertThat(adapter.findAll().get(FiatCurrency.PLN)).satisfies(deposit -> {
            assertThat(deposit.amount()).isEqualByComparingTo("35000.50");
            assertThat(deposit.updatedAt()).isEqualTo(SECOND);
        });
    }

    @Test
    void keepsBothCurrenciesApart() {
        adapter.save(FiatCurrency.PLN, new BigDecimal("30000"), FIRST);
        adapter.save(FiatCurrency.USD, new BigDecimal("2500"), FIRST);

        assertThat(adapter.findAll()).containsOnlyKeys(FiatCurrency.PLN, FiatCurrency.USD);
        assertThat(adapter.findAll().get(FiatCurrency.USD).amount()).isEqualByComparingTo("2500");
    }
}
