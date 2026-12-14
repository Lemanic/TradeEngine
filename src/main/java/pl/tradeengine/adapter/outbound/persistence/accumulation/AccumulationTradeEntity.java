package pl.tradeengine.adapter.outbound.persistence.accumulation;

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
import pl.tradeengine.domain.accumulation.AccumulationTrade;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * One signal of the accumulation dry run ({@code sql/accumulation_dry_run_trade_schema.sql}). Prices and amounts in the
 * candle scale, {@code NUMERIC(38, 18)}; oscillator values and exposure as plain doubles.
 */
@Entity
@Getter
@Setter
@Table(name = "accumulation_dry_run_trade")
public class AccumulationTradeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "symbol", nullable = false, length = 64)
    private String symbol;

    /** Which dry run wrote the row ({@code H4}, {@code H8}); sql/accumulation_dry_run_trade_variant.sql adds it on prod. */
    @Column(name = "variant", nullable = false, length = 16)
    private String variant;

    @Enumerated(EnumType.STRING)
    @Column(name = "side", nullable = false, length = 8)
    private AccumulationTrade.Side side;

    @Column(name = "signal_time", nullable = false)
    private OffsetDateTime signalTime;

    @Column(name = "cycle_number", nullable = false)
    private int cycle;

    @Column(name = "number_in_cycle", nullable = false)
    private int numberInCycle;

    @Column(name = "price", nullable = false, precision = 38, scale = 18)
    private BigDecimal price;

    @Column(name = "executed", nullable = false)
    private boolean executed;

    @Column(name = "skip_reason", length = 200)
    private String skipReason;

    @Column(name = "btc", nullable = false, precision = 38, scale = 18)
    private BigDecimal btc;

    @Column(name = "usd", nullable = false, precision = 38, scale = 18)
    private BigDecimal usd;

    @Column(name = "context_wt1", nullable = false)
    private double contextWt1;

    @Column(name = "window_wt1", nullable = false)
    private double windowWt1;

    @Column(name = "entry_wt1", nullable = false)
    private double entryWt1;

    @Column(name = "equity_after", nullable = false, precision = 38, scale = 18)
    private BigDecimal equityAfter;

    @Column(name = "cash_after", nullable = false, precision = 38, scale = 18)
    private BigDecimal cashAfter;

    @Column(name = "btc_after", nullable = false, precision = 38, scale = 18)
    private BigDecimal btcAfter;

    @Column(name = "core_btc_after", nullable = false, precision = 38, scale = 18)
    private BigDecimal coreBtcAfter;

    @Column(name = "exposure_after", nullable = false)
    private double exposureAfter;

    @Column(name = "recorded_at", nullable = false)
    private OffsetDateTime recordedAt;
}
