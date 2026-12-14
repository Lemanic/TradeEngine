package pl.tradeengine.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The first dry run (since 2026-12-12): buy H4 &gt; M15 &gt; M5 −60/−50, sell D1 &gt; M15 &gt; M5 +40/+40, history rows
 * {@code H4}, messages without a prefix — as before the second run existed.
 */
@ConfigurationProperties(prefix = "accumulation.dry-run")
public class AccumulationDryRunProperties extends AbstractAccumulationDryRunProperties {

    public AccumulationDryRunProperties() {
        super("H4", "accumulation-floor-budget.json", new Layers("H4", "M15", "M5", 60, 50), new Layers("D1", "M15", "M5", 40, 40));
    }
}
