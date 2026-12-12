package pl.tradeengine.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.tradeengine.adapter.inbound.telegram.PriceAlertCommands;
import pl.tradeengine.application.service.pricealert.PriceAlertService;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.pricealert.PriceAlertRepository;

import java.time.Clock;

/**
 * Alerty cenowe z Telegrama. Istnieją zawsze, ale ceny dostają tylko ze zbierania świec
 * ({@link MarketDataConfig}, {@code market-data.hyperliquid.enabled}) — bez niego komenda
 * odpowiada „brak świeżej ceny” i nic nie zapisuje.
 *
 * <p>Rynki czytane z tej samej listy co zbieranie, ale tu, nie przez bean {@code candleMarkets},
 * bo ten istnieje tylko przy włączonym zbieraniu.
 */
@Configuration
public class PriceAlertConfig {

    @Bean
    public PriceAlertService priceAlertService(PriceAlertRepository priceAlertRepository,
                                               NotificationPublisher notificationPublisher,
                                               MarketDataProperties marketDataProperties) {
        return new PriceAlertService(priceAlertRepository, notificationPublisher,
                MarketDataConfig.markets(marketDataProperties.getHyperliquid().getMarkets()), Clock.systemUTC());
    }

    @Bean
    public PriceAlertCommands priceAlertCommands(PriceAlertService priceAlertService) {
        return new PriceAlertCommands(priceAlertService);
    }
}
