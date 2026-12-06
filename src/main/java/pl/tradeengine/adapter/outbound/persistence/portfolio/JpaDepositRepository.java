package pl.tradeengine.adapter.outbound.persistence.portfolio;

import org.springframework.data.jpa.repository.JpaRepository;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

public interface JpaDepositRepository extends JpaRepository<DepositEntity, FiatCurrency> {
}
