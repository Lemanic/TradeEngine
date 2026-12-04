package pl.tradeengine.application.service.portfolio;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class DepositServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T09:15:42.731Z");

    private final InMemoryDepositRepository repository = new InMemoryDepositRepository();
    private final DepositService service =
            new DepositService(repository, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void listsEveryCurrencyEvenWhenNothingWasEverSet() {
        assertThat(service.list())
                .extracting(Deposit::currency, deposit -> deposit.amount().signum(),
                        Deposit::updatedAt)
                .containsExactly(
                        tuple(FiatCurrency.USD, 0, null),
                        tuple(FiatCurrency.PLN, 0, null));
    }

    @Test
    void updateReplacesTheTotalAndStampsItToTheSecond() {
        service.update(FiatCurrency.PLN, new BigDecimal("30000"));
        Deposit second = service.update(FiatCurrency.PLN, new BigDecimal("35000"));

        assertThat(second.amount()).isEqualByComparingTo("35000");
        assertThat(second.updatedAt()).isEqualTo(Instant.parse("2026-12-04T09:15:42Z"));
        assertThat(service.list())
                .filteredOn(deposit -> deposit.currency() == FiatCurrency.PLN)
                .singleElement()
                .satisfies(deposit -> assertThat(deposit.amount()).isEqualByComparingTo("35000"));
    }
}
