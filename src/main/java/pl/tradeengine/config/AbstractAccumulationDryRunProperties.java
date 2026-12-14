package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import pl.tradeengine.domain.accumulation.AccumulationLedger;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * What a momentum accumulation dry run needs: signals and a virtual account on live Hyperliquid candles, Telegram
 * messages, no orders. Needs {@code market-data.hyperliquid.enabled: true} — it listens to the collected candles.
 * Defaults are the plan chosen in {@code docs/momentum-accumulation-research.md} 3.11: buying zone down to 30k, survival
 * floor 20k with at most −70% of the deposits there, a 30% base on the first buy (part 3.14), 2x cap, 500 USD + 500 USD
 * at 35k, a sale repays the loan, no stop. Each dry run is one subclass with its own prefix, rules and state file.
 */
@Getter
@Setter
public abstract class AbstractAccumulationDryRunProperties {

    private boolean enabled = false;

    /** Names the run in the history table ({@code accumulation_dry_run_trade.variant}). */
    private String variant;

    /** Put in front of every Telegram message of this run, so two runs can be told apart. */
    private String messagePrefix = "";

    /** {@code false}: no Telegram at all, the history table only (a silent run). */
    private boolean notify = true;

    /** The app symbol of the collected market (the {@code symbol} of its {@code market-data} entry). */
    private String symbol = "BTCUSD";

    /** The virtual account survives restarts here; relative to the working directory. */
    private String stateFile;

    private double startCapital = 500;

    /** The survival floor: the account must live through it (liquidation always lower); no buys at or below it. */
    private double floorPrice = 20_000;

    /** The end of the buying zone: the budget is spread over the levels down to this price. */
    private double targetPrice = 30_000;

    /** Share of everything deposited that may be lost if the price stops exactly at the survival floor. */
    private double lossAtFloor = 0.70;

    /** Share of equity bought at once on the first buy (the base position), on top of its packet. */
    private double basePositionShare = 0.30;

    /** The position never exceeds this × equity at the moment of buying (a falling price still raises it). */
    private double maxLeverage = 2.0;

    /** Width of one buy level, in %: the budget is spread evenly over the levels down to the floor. */
    private double stepPct = 2.5;

    /** Funding on the whole position, a year; 0.1095 = 0.01% per 8 h, the usual base rate. */
    private double fundingApr = 0.1095;

    /** Funding for this many days is kept out of the budget. */
    private int fundingReserveDays = 30;

    /** Hyperliquid BTC: half of the initial margin at the 40x maximum. */
    private double maintenanceMargin = 0.0125;

    /** Hyperliquid refuses smaller orders. */
    private double minOrderUsd = 10;

    /** A warning once the price is less than this % above the liquidation price. */
    private double liquidationWarningPct = 20;

    /** Planned deposits, each once, the first time the price closes at or below its level. */
    private List<TopUpLevel> topUps = new ArrayList<>(List.of(new TopUpLevel(35_000, 500)));

    private AccumulationLedger.SellMode sellMode = AccumulationLedger.SellMode.REPAY_LOAN;

    /** A signal from a candle closed longer ago than this (a gap filled late) is logged, not acted on. */
    private Duration maxSignalDelay = Duration.ofMinutes(15);

    private Layers buy;

    private Layers sell;

    protected AbstractAccumulationDryRunProperties(String variant, String stateFile, Layers buy, Layers sell) {
        this.variant = variant;
        this.stateFile = stateFile;
        this.buy = buy;
        this.sell = sell;
    }

    @Getter
    @Setter
    public static class TopUpLevel {
        private double price;
        private double usd;

        public TopUpLevel() {
        }

        TopUpLevel(double price, double usd) {
            this.price = price;
            this.usd = usd;
        }
    }

    /**
     * One side of the rule. Levels are distances from zero: buying waits for wt1 below −level, selling for wt1 above
     * +level. Intervals by name: a collected timeframe ({@code H4}, {@code M15}) or one built from M5 ({@code M10}).
     */
    @Getter
    @Setter
    public static class Layers {
        private String context;
        private String window;
        private String entry;
        private double contextLevel;
        private double windowLevel;
        /** The next signal of a cycle at least this % beyond the previous one. */
        private double minStepPct = 1;
        /** The cycle ends this many context closes after the context turn. */
        private int contextBarsAfterTurn = 3;

        public Layers() {
        }

        Layers(String context, String window, String entry, double contextLevel, double windowLevel) {
            this.context = context;
            this.window = window;
            this.entry = entry;
            this.contextLevel = contextLevel;
            this.windowLevel = windowLevel;
        }
    }
}
