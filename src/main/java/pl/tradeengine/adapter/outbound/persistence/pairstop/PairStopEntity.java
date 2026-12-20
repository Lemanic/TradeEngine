package pl.tradeengine.adapter.outbound.persistence.pairstop;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Stop pary. Zakończony (wyzwolony, usunięty, zakończony ręcznym zamknięciem) zostaje w tabeli jako
 * historia z wynikiem z chwili końca; aktywny jest najwyżej jeden.
 */
@Entity
@Getter
@Setter
@Table(name = "pair_stop")
public class PairStopEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "long_coin", nullable = false, length = 32)
    private String longCoin;

    @Column(name = "short_coin", nullable = false, length = 32)
    private String shortCoin;

    @Column(name = "level_usd", nullable = false, precision = 24, scale = 8)
    private BigDecimal levelUsd;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private PairStopStatus status;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "closed_at")
    private OffsetDateTime closedAt;

    @Column(name = "closed_pnl_usd", precision = 24, scale = 8)
    private BigDecimal closedPnlUsd;
}
