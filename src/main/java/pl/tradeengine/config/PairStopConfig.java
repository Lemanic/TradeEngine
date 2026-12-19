package pl.tradeengine.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.tradeengine.adapter.inbound.telegram.PairStopCommands;
import pl.tradeengine.adapter.outbound.hyperliquid.AgentKey;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidPairPositionSource;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import java.time.Clock;

/**
 * SL na parze ({@code pair-stop.enabled}, w prod włączony). Ceny dostaje ze strumienia świec —
 * {@link MarketDataConfig} przekazuje mu każdą aktualizację obok alertów cenowych — więc bez zbierania
 * świec start się przerywa: stop bez cen nigdy by nie zadziałał, a wyglądałby na włączony.
 *
 * <p>Brak adresu subkonta nie przerywa startu (jak w portfelu): komenda odpowie, że nie może odczytać
 * pozycji, a w logu jest ostrzeżenie.
 */
@Configuration
@ConditionalOnProperty(prefix = "pair-stop", name = "enabled", havingValue = "true")
public class PairStopConfig {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PairStopConfig.class);

    @Bean(initMethod = "start", destroyMethod = "stop")
    public PairStopService pairStopService(PairStopProperties properties,
                                           MarketDataProperties marketDataProperties,
                                           PairStopRepository pairStopRepository,
                                           HyperliquidClient hyperliquidClient,
                                           NotificationPublisher notificationPublisher) {
        if (!marketDataProperties.getHyperliquid().isEnabled()) {
            throw new IllegalStateException("pair-stop.enabled wymaga market-data.hyperliquid.enabled: true "
                    + "— bez zbierania swiec SL na parze nie ma cen");
        }
        if (properties.getAddress() == null || properties.getAddress().isBlank()) {
            log.warn("pair-stop.enabled, ale brak PAIR_STOP_ADDRESS — /sl odpowie, ze nie moze odczytac pozycji");
        }
        checkAgentKey(properties.getAgentKey());
        return new PairStopService(pairStopRepository,
                new HyperliquidPairPositionSource(hyperliquidClient, properties.getBaseUrl(), properties.getAddress()),
                notificationPublisher,
                MarketDataConfig.markets(marketDataProperties.getHyperliquid().getMarkets()),
                Clock.systemUTC(), properties.getMaxPriceAge(), properties.getBlindAfter(),
                properties.getRefreshInterval());
    }

    /**
     * Etap 0 klucza nie używa, więc zły klucz nie przerywa startu — alerty SL działają dalej, a w logu jest
     * błąd. Przy etapie 1 (zamykanie) zły albo brakujący klucz będzie przerywał start: stop, który ma zamknąć
     * parę, a nie może podpisać zlecenia, nie może wyglądać na włączony.
     */
    static void checkAgentKey(String raw) {
        try {
            if (AgentKey.fromConfig(raw).isPresent()) {
                log.info("Klucz agenta HL (PAIR_STOP_AGENT_KEY): ustawiony — etap 0 jeszcze go nie uzywa");
            }
        } catch (IllegalArgumentException e) {
            // Komunikat AgentKey nie cytuje wartości.
            log.error("{} — SL pary dziala dalej tylko jako alert", e.getMessage());
        }
    }

    @Bean
    public PairStopCommands pairStopCommands(PairStopService pairStopService) {
        return new PairStopCommands(pairStopService);
    }
}
