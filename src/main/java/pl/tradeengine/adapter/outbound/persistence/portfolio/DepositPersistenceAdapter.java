package pl.tradeengine.adapter.outbound.persistence.portfolio;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;
import pl.tradeengine.domain.port.portfolio.DepositRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;

@Repository
public class DepositPersistenceAdapter implements DepositRepository {

    private final JpaDepositRepository jpaRepository;

    public DepositPersistenceAdapter(JpaDepositRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public Map<FiatCurrency, Deposit> findAll() {
        Map<FiatCurrency, Deposit> all = new EnumMap<>(FiatCurrency.class);
        jpaRepository.findAll().forEach(entity -> all.put(entity.getCurrency(), toDomain(entity)));
        return all;
    }

    @Override
    @Transactional
    public Deposit save(FiatCurrency currency, BigDecimal amount, Instant updatedAt) {
        DepositEntity entity = jpaRepository.findById(currency).orElseGet(DepositEntity::new);
        entity.setCurrency(currency);
        entity.setAmount(amount);
        entity.setUpdatedAt(updatedAt.atOffset(ZoneOffset.UTC));
        return toDomain(jpaRepository.save(entity));
    }

    private static Deposit toDomain(DepositEntity entity) {
        return new Deposit(entity.getCurrency(), entity.getAmount(),
                entity.getUpdatedAt().toInstant());
    }
}
