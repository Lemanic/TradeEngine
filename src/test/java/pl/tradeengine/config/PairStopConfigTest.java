package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.adapter.inbound.telegram.PairStopCommands;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.application.service.pairstop.InMemoryPairStopRepository;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Włączanie SL na parze: wyłączony nie tworzy niczego, włączony bez zbierania świec przerywa start
 * (stop bez cen wyglądałby na włączony, a nigdy by nie zadziałał), brak adresu startu nie przerywa.
 */
class PairStopConfigTest {

    @Configuration
    @EnableConfigurationProperties({PairStopProperties.class, MarketDataProperties.class})
    static class Collaborators {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Collaborators.class, PairStopConfig.class)
            .withBean(PairStopRepository.class, InMemoryPairStopRepository::new)
            .withBean(NotificationPublisher.class, FakeNotificationPublisher::new)
            .withBean(HyperliquidClient.class, () -> new HyperliquidClient(RestClient.builder().build()))
            // Odświeżanie od razu po starcie — tu na nieistniejący adres, więc tylko błąd w logu.
            .withPropertyValues("pair-stop.base-url=http://127.0.0.1:9", "pair-stop.refresh-interval=1h");

    @Test
    void offByDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(PairStopService.class);
            assertThat(context).doesNotHaveBean(PairStopCommands.class);
        });
    }

    @Test
    void enabledWithoutCandleCollectionFailsTheStart() {
        runner.withPropertyValues("pair-stop.enabled=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("market-data.hyperliquid.enabled");
        });
    }

    @Test
    void enabledWithCandleCollectionStarts_evenWithoutAnAddress() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PairStopService.class);
            assertThat(context).hasSingleBean(PairStopCommands.class);
        });
    }

    @Test
    void aMalformedAgentKeyDoesNotStopTheAlerts() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true",
                "pair-stop.agent-key=0x1234").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PairStopService.class);
        });
    }

    @Test
    void theAgentKeyBindsFromItsProperty() {
        runner.withPropertyValues("pair-stop.agent-key=0x" + "11".repeat(32)).run(context ->
                assertThat(context.getBean(PairStopProperties.class).getAgentKey()).isEqualTo("0x" + "11".repeat(32)));
    }

    @Test
    void autoCloseWithoutAnAgentKeyFailsTheStart() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true",
                "pair-stop.auto-close=true", "pair-stop.address=0x" + "ab".repeat(20)).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("PAIR_STOP_AGENT_KEY");
        });
    }

    @Test
    void autoCloseWithAMalformedKeyFailsTheStart() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true",
                "pair-stop.auto-close=true", "pair-stop.address=0x" + "ab".repeat(20),
                "pair-stop.agent-key=0x1234").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void autoCloseWithoutAnAddressFailsTheStart() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true",
                "pair-stop.auto-close=true", "pair-stop.agent-key=0x" + "11".repeat(32)).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("PAIR_STOP_ADDRESS");
        });
    }

    @Test
    void autoCloseWithKeyAndAddressStarts() {
        runner.withPropertyValues("pair-stop.enabled=true", "market-data.hyperliquid.enabled=true",
                "pair-stop.auto-close=true", "pair-stop.address=0x" + "ab".repeat(20),
                "pair-stop.agent-key=0x" + "11".repeat(32)).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PairStopService.class);
        });
    }

    @Test
    void autoCloseIsOffByDefault() {
        runner.run(context -> assertThat(context.getBean(PairStopProperties.class).isAutoClose()).isFalse());
    }
}
