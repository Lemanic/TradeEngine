package pl.tradeengine.adapter.outbound.persistence.pairstop;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Założenie ({@code from_level_usd} pusty) albo przesunięcie stopu, z wynikiem pary w tej chwili. */
@Entity
@Getter
@Setter
@Table(name = "pair_stop_change")
public class PairStopChangeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pair_stop_id", nullable = false)
    private Long pairStopId;

    @Column(name = "from_level_usd", precision = 24, scale = 8)
    private BigDecimal fromLevelUsd;

    @Column(name = "to_level_usd", nullable = false, precision = 24, scale = 8)
    private BigDecimal toLevelUsd;

    @Column(name = "pnl_usd", nullable = false, precision = 24, scale = 8)
    private BigDecimal pnlUsd;

    @Column(name = "changed_at", nullable = false)
    private OffsetDateTime changedAt;
}
