package pl.tradeengine.domain.port.portfolio;

import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/** The deposit totals, one per currency. A currency never set is simply absent from the map. */
public interface DepositRepository {

    Map<FiatCurrency, Deposit> findAll();

    Deposit save(FiatCurrency currency, BigDecimal amount, Instant updatedAt);
}
