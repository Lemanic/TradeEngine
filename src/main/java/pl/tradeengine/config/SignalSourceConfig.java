package pl.tradeengine.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.tradeengine.application.service.SignalSources;

/**
 * Przełącznik źródła sygnałów — zawsze, niezależnie od {@code market-data.hyperliquid.enabled},
 * bo kontroler webhooków pyta o niego przy każdym alercie z TradingView.
 */
@Configuration
public class SignalSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(SignalSourceConfig.class);

    @Bean
    public SignalSources signalSources(MarketDataProperties properties) {
        MarketDataProperties.Signals signals = properties.getSignals();
        SignalSources sources = new SignalSources(signals.getDivergences(), signals.getMomentumPriceFvg());
        if (sources.anyFromHyperliquid() && !properties.getHyperliquid().isEnabled()) {
            throw new IllegalStateException("market-data.signals ustawia zrodlo HL, ale"
                    + " market-data.hyperliquid.enabled jest wylaczone — bez swiec te sygnaly by zniknely");
        }
        log.info("Zrodla sygnalow: dywergencje={}, momentum/cena/FVG={}, FVG W1={}", sources.divergences(),
                sources.momentumPriceFvg(), signals.isW1Fvg());
        return sources;
    }
}
