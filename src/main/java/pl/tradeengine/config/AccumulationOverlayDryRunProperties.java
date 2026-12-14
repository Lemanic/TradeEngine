package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The third dry run (2026-12): TAO as HODL plus a leveraged overlay ({@code docs/momentum-accumulation-research.md}
 * 3.29) — 1000 USD of TAO bought at the start and held, on a buy signal 25% of equity borrowed more up to 1.25x, the
 * loan repaid on a sell signal or at the take profit +5% over the overlay's average, no stop. Signals of the TAO grid
 * (part 3.27): buy H8 &gt; M10 &gt; M5 −60/−50, sell D2 &gt; M10 &gt; M5 +30/+40. Its own account file, history rows
 * {@code TAO}, messages prefixed {@code TAO · }. Needs {@code market-data.hyperliquid.enabled: true} and the symbol
 * among the collected markets.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "accumulation.overlay-tao")
public class AccumulationOverlayDryRunProperties {

    private boolean enabled = false;

    /** Names the run in the history table ({@code accumulation_dry_run_trade.variant}, at most 16 characters). */
    private String variant = "TAO";

    private String messagePrefix = "TAO · ";

    /** {@code false}: no Telegram at all, the history table only. */
    private boolean notify = true;

    /** The app symbol of the collected market. */
    private String symbol = "TAOBUSD";

    /** The virtual account survives restarts here; relative to the working directory. */
    private String stateFile = "accumulation-tao-overlay.json";

    /** Buys the core at the first live price — that is HODL, the benchmark. */
    private double startCapital = 1000;

    /** The position never exceeds this × equity at the moment of buying. */
    private double maxLeverage = 1.25;

    /** One buy borrows this share of equity (cut to the cap). */
    private double packetShare = 0.25;

    /** The loan is repaid when the price is this % above the overlay's average buy price; 0 = only on sell signals. */
    private double takeProfitPct = 5;

    /** Funding on the loan, a year; 0.1095 = 0.01% per 8 h, the usual base rate. */
    private double fundingApr = 0.1095;

    /** Hyperliquid TAO: half of the initial margin at the 5x maximum. */
    private double maintenanceMargin = 0.10;

    /** Hyperliquid refuses smaller orders. */
    private double minOrderUsd = 10;

    /** A warning once the price is less than this % above the liquidation price. */
    private double liquidationWarningPct = 20;

    /** A signal from a candle closed longer ago than this (a gap filled late) is logged, not acted on. */
    private Duration maxSignalDelay = Duration.ofMinutes(15);

    private AbstractAccumulationDryRunProperties.Layers buy = new AbstractAccumulationDryRunProperties.Layers("H8", "M10", "M5", 60, 50);

    private AbstractAccumulationDryRunProperties.Layers sell = new AbstractAccumulationDryRunProperties.Layers("D2", "M10", "M5", 30, 40);
}
