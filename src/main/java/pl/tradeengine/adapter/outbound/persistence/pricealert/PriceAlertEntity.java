package pl.tradeengine.adapter.outbound.persistence.pricealert;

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
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Alert cenowy. Odpalony ({@code TRIGGERED}, z czasem i ceną odpalenia) albo anulowany
 * ({@code CANCELLED}, z czasem) zostaje w tabeli jako historia — {@code /del} starego numeru
 * odpowiada wtedy, co się z nim stało, zamiast „nie ma takiego”. Ceny w skali świec ({@code NUMERIC(38, 18)}), bo PEPE za
 * sztukę kosztuje ~0.000004.
 */
@Entity
@Getter
@Setter
@Table(name = "price_alert")
public class PriceAlertEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "symbol", nullable = false, length = 64)
    private String symbol;

    /** Drugi rynek alertu na ratio ({@code symbol/quote_symbol}); {@code null} = zwykły alert na cenę. */
    @Column(name = "quote_symbol", length = 64)
    private String quoteSymbol;

    @Column(name = "target_price", nullable = false, precision = 38, scale = 18)
    private BigDecimal targetPrice;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 8)
    private PriceAlertDirection direction;

    @Column(name = "note", nullable = false, length = 500)
    private String note;

    @Column(name = "reference_price", nullable = false, precision = 38, scale = 18)
    private BigDecimal referencePrice;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private PriceAlertStatus status;

    @Column(name = "triggered_at")
    private OffsetDateTime triggeredAt;

    @Column(name = "trigger_price", precision = 38, scale = 18)
    private BigDecimal triggerPrice;

    @Column(name = "cancelled_at")
    private OffsetDateTime cancelledAt;
}
