package pl.tradeengine.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import pl.tradeengine.adapter.inbound.telegram.PairStopCommands;
import pl.tradeengine.adapter.outbound.hyperliquid.AgentKey;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidPairCloser;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidPairPositionSource;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidSigner;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.pairstop.PairCloser;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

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
        HyperliquidPairPositionSource positions =
                new HyperliquidPairPositionSource(hyperliquidClient, properties.getBaseUrl(), properties.getAddress());
        PairCloser closer = null;
        Executor closeExecutor = Runnable::run;
        if (properties.isAutoClose()) {
            closer = closer(properties, hyperliquidClient, positions);
            closeExecutor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "pair-stop-close");
                thread.setDaemon(true);
                return thread;
            });
        } else {
            checkAgentKey(properties.getAgentKey());
        }
        return new PairStopService(pairStopRepository, positions, notificationPublisher,
                MarketDataConfig.markets(marketDataProperties.getHyperliquid().getMarkets()),
                Clock.systemUTC(), properties.getMaxPriceAge(), properties.getBlindAfter(),
                properties.getRefreshInterval(), closer, closeExecutor);
    }

    /**
     * Etap 1. Sieć (mainnet/testnet) wynika z {@code base-url}: podpis zawiera sieć, więc rozjazd między adresem a
     * podpisem skończyłby się odrzuconym zleceniem w chwili, gdy stop ma zamknąć parę — lepiej nie mieć go wcale.
     */
    static PairCloser closer(PairStopProperties properties, HyperliquidClient hyperliquidClient,
                             HyperliquidPairPositionSource positions) {
        AgentKey key = AgentKey.fromConfig(properties.getAgentKey()).orElseThrow(() -> new IllegalStateException(
                "pair-stop.auto-close wymaga PAIR_STOP_AGENT_KEY (klucz portfela API)"));
        if (properties.getAddress() == null || properties.getAddress().isBlank()) {
            throw new IllegalStateException("pair-stop.auto-close wymaga PAIR_STOP_ADDRESS");
        }
        boolean mainnet = !properties.getBaseUrl().contains("testnet");
        RestClient restClient = RestClient.builder().requestFactory(closeRequestFactory()).build();
        HyperliquidExchange exchange = new HyperliquidExchange(restClient, properties.getBaseUrl(),
                new HyperliquidSigner(key, mainnet), System::currentTimeMillis);
        log.warn("SL pary ZAMYKA PARE: agent {}, {}, {}, poslizg {}", key.address(), mainnet ? "MAINNET" : "testnet",
                properties.isSubaccount() ? "subkonto" : "konto agenta", properties.getCloseSlippage());
        return new HyperliquidPairCloser(hyperliquidClient, exchange, positions, properties.getBaseUrl(),
                properties.getAddress(), properties.isSubaccount() ? properties.getAddress() : null,
                properties.getCloseSlippage(), System::currentTimeMillis);
    }

    /** Krótko: zamknięcie, które czeka 30 s na odpowiedź, i tak jest już po złej cenie. */
    private static SimpleClientHttpRequestFactory closeRequestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(10));
        return factory;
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
