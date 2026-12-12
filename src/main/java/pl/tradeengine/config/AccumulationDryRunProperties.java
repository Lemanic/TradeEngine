package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.model.Timeframe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The momentum accumulation run „dry” on live Hyperliquid candles: signals and a virtual account, Telegram messages,
 * no orders. Needs {@code market-data.hyperliquid.enabled: true} — it listens to the collected candles. Defaults are
 * the plan chosen in {@code docs/momentum-accumulation-research.md} 3.11: buying zone down to 30k, survival floor 20k
 * with at most −70% of the deposits there, a 30% base on the first buy (part 3.14), 2x cap, 500 USD + 500 USD at 35k, a sale
 * repays the loan, no stop.
 */
@ConfigurationProperties(prefix = "accumulation.dry-run")
@Getter
@Setter
public class AccumulationDryRunProperties {

    private boolean enabled = false;

    /** The app symbol of the collected market (the {@code symbol} of its {@code market-data} entry). */
    private String symbol = "BTCUSD";

    /** The virtual account survives restarts here; relative to the working directory. */
    private String stateFile = "accumulation-floor-budget.json";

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

    private Layers buy = new Layers(Timeframe.H4, Timeframe.M15, Timeframe.M5, 60, 50);

    private Layers sell = new Layers(Timeframe.D1, Timeframe.M15, Timeframe.M5, 40, 40);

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
     * +level.
     */
    @Getter
    @Setter
    public static class Layers {
        private Timeframe context;
        private Timeframe window;
        private Timeframe entry;
        private double contextLevel;
        private double windowLevel;
        /** The next signal of a cycle at least this % beyond the previous one. */
        private double minStepPct = 1;
        /** The cycle ends this many context closes after the context turn. */
        private int contextBarsAfterTurn = 3;

        public Layers() {
        }

        Layers(Timeframe context, Timeframe window, Timeframe entry, double contextLevel, double windowLevel) {
            this.context = context;
            this.window = window;
            this.entry = entry;
            this.contextLevel = contextLevel;
            this.windowLevel = windowLevel;
        }
    }
}
