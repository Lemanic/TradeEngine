package pl.tradeengine.adapter.outbound.persistence.portfolio;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Net deposits in one currency. The currency is the primary key: one running total each. */
@Entity
@Getter
@Setter
@Table(name = "portfolio_deposit")
public class DepositEntity {

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "currency", nullable = false, length = 3)
    private FiatCurrency currency;

    @Column(name = "amount", nullable = false, precision = 20, scale = 2)
    private BigDecimal amount;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
