package pl.tradeengine.adapter.outbound.persistence.candle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Timeframe;

import java.time.OffsetDateTime;

@Entity
@Getter
@Setter
@Table(name = "shadow_divergence", uniqueConstraints = @UniqueConstraint(
        name = "uq_shadow_divergence", columnNames = {"symbol", "timeframe", "direction", "candle_close_time"}))
public class ShadowDivergenceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "symbol", nullable = false, length = 32)
    private String symbol;

    @Enumerated(EnumType.STRING)
    @Column(name = "timeframe", nullable = false, length = 8)
    private Timeframe timeframe;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 8)
    private Direction direction;

    @Column(name = "candle_close_time", nullable = false)
    private OffsetDateTime candleCloseTime;

    @Column(name = "pivot_open_time", nullable = false)
    private OffsetDateTime pivotOpenTime;

    @Column(name = "osc_pivot", nullable = false)
    private double oscPivot;

    @Column(name = "osc_previous", nullable = false)
    private double oscPrevious;

    @Column(name = "price_pivot", nullable = false)
    private double pricePivot;

    @Column(name = "price_previous", nullable = false)
    private double pricePrevious;

    @Column(name = "detected_at", nullable = false)
    private OffsetDateTime detectedAt;
}
