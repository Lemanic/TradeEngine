package pl.tradeengine;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import pl.tradeengine.config.AccumulationDryRunH8Properties;
import pl.tradeengine.config.AccumulationDryRunProperties;
import pl.tradeengine.config.AccumulationOverlayDryRunProperties;
import pl.tradeengine.config.PairStopProperties;
import pl.tradeengine.config.MarketDataProperties;
import pl.tradeengine.config.PortfolioProperties;
import pl.tradeengine.config.StrategyProperties;

@SpringBootApplication
@EnableConfigurationProperties({StrategyProperties.class, PortfolioProperties.class, MarketDataProperties.class,
        AccumulationDryRunProperties.class, AccumulationDryRunH8Properties.class,
        AccumulationOverlayDryRunProperties.class, PairStopProperties.class})
public class TradeengineApplication {

	static void main(String[] args) {
		SpringApplication.run(TradeengineApplication.class, args);
	}

}
