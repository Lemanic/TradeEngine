package pl.tradeengine.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The second dry run (2026-12): the best pair of the timeframe grids, buy H8 &gt; M10 &gt; M5 −50/−50, sell H12 &gt; M10
 * &gt; M5 +50/+40 ({@code docs/momentum-accumulation-research.md} 3.15–3.16), on the same plan, its own account and
 * state file, history rows {@code H8}, messages prefixed {@code H8 · }. M10 is built by the dry run from M5.
 */
@ConfigurationProperties(prefix = "accumulation.dry-run-h8")
public class AccumulationDryRunH8Properties extends AbstractAccumulationDryRunProperties {

    public AccumulationDryRunH8Properties() {
        super("H8", "accumulation-h8-floor-budget.json", new Layers("H8", "M10", "M5", 50, 50), new Layers("H12", "M10", "M5", 50, 40));
        setMessagePrefix("H8 · ");
    }
}
