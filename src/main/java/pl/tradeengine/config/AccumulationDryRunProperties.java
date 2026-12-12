package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import pl.tradeengine.domain.model.Timeframe;

import java.time.Duration;

/**
 * The momentum accumulation run „dry” on live Hyperliquid candles: signals and a virtual account, Telegram messages,
 * no orders. Needs {@code market-data.hyperliquid.enabled: true} — it listens to the collected candles. Defaults are
 * the rules of {@code docs/momentum-accumulation-leverage-rules.txt}.
 */
@ConfigurationProperties(prefix = "accumulation.dry-run")
@Getter
@Setter
public class AccumulationDryRunProperties {

    private boolean enabled = false;

    /** The app symbol of the collected market (the {@code symbol} of its {@code market-data} entry). */
    private String symbol = "BTCUSD";

    /** The virtual account survives restarts here; relative to the working directory. */
    private String stateFile = "accumulation-dry-run.json";

    private double startCapital = 1000;

    /** Share of current equity per buy. */
    private double buyFraction = 0.20;

    /** The position never exceeds this × equity at the moment of buying. */
    private double maxExposure = 2.0;

    /** Share of all BTC bought that is never sold. */
    private double coreFraction = 0.50;

    /** A signal from a candle closed longer ago than this (a gap filled late) is logged, not acted on. */
    private Duration maxSignalDelay = Duration.ofMinutes(15);

    private Layers buy = new Layers(Timeframe.H4, Timeframe.M15, Timeframe.M5, 60, 50);

    private Layers sell = new Layers(Timeframe.D1, Timeframe.M15, Timeframe.M5, 40, 40);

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
