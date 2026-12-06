package pl.tradeengine.application.service.portfolio;

import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;
import pl.tradeengine.domain.port.portfolio.DepositRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/** Fake zgodny z konwencja repo: repozytoriow nie mockujemy. */
public class InMemoryDepositRepository implements DepositRepository {

    private final Map<FiatCurrency, Deposit> stored = new EnumMap<>(FiatCurrency.class);

    @Override
    public Map<FiatCurrency, Deposit> findAll() {
        return new EnumMap<>(stored);
    }

    @Override
    public Deposit save(FiatCurrency currency, BigDecimal amount, Instant updatedAt) {
        Deposit saved = new Deposit(currency, amount, updatedAt);
        stored.put(currency, saved);
        return saved;
    }

    public void clear() {
        stored.clear();
    }
}
