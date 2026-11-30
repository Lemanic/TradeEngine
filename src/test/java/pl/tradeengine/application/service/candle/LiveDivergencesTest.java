package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.Test;
import pl.tradeengine.TestFixtures;
import pl.tradeengine.application.service.WebhookChainHarness;
import pl.tradeengine.domain.event.DivergenceDetectedEvent;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** Dywergencja ze swiec jako prawdziwy sygnal — te same drzwi co webhook /divergence, zrodlo HL. */
class LiveDivergencesTest {

    private static final Instant CLOSE = Instant.parse("2026-11-28T16:00:00Z");

    private static ShadowDivergence divergence(Instant close) {
        return new ShadowDivergence(7L, TestFixtures.BTC, Timeframe.H8, Direction.SHORT, close,
                close.minus(Duration.ofHours(16)), 40, 62, 100, 99, close);
    }

    @Test
    void goesThroughTheWebhookPath_storedAtItsCandleClose_withANewIdInDivergenceSignal() {
        WebhookChainHarness h = WebhookChainHarness.silent();
        LiveDivergences live = new LiveDivergences(h.service, Duration.ofMinutes(15),
                new MutableClock(CLOSE.plusSeconds(5)));

        live.onDivergence(divergence(CLOSE));

        DivergenceDetectedEvent event = h.scenario.firstOfType(DivergenceDetectedEvent.class);
        assertThat(event.signal().getDetectedAt()).isEqualTo(CLOSE.atZone(ZoneOffset.UTC));
        assertThat(event.signal().getTimeframe()).isEqualTo(Timeframe.H8);
        assertThat(event.signal().getDirection()).isEqualTo(Direction.SHORT);
        // id z shadow_divergence nie przechodzi do divergence_signal — to inna tabela
        assertThat(h.divergenceRepo.findAll()).singleElement()
                .satisfies(saved -> assertThat(saved.getId()).isNotEqualTo(7L));
    }

    @Test
    void itsAlertsAreLabelledHyperliquid() {
        WebhookChainHarness h = WebhookChainHarness.returningAlerts(TestFixtures.alert(WebhookChainHarness.SCENARIO_NAME));
        LiveDivergences live = new LiveDivergences(h.service, Duration.ofMinutes(15),
                new MutableClock(CLOSE.plusSeconds(5)));

        live.onDivergence(divergence(CLOSE));

        assertThat(h.publisher.allAlerts()).singleElement()
                .satisfies(a -> assertThat(a.getDescription()).startsWith("HL · TEST ALERT"));
    }

    @Test
    void aDivergenceFromACandleThatClosedLongAgoStaysOutOfTheStrategy() {
        WebhookChainHarness h = WebhookChainHarness.silent();
        LiveDivergences live = new LiveDivergences(h.service, Duration.ofMinutes(15),
                new MutableClock(CLOSE.plus(Duration.ofMinutes(16))));

        live.onDivergence(divergence(CLOSE));

        assertThat(h.scenario.seen()).isEmpty();
        assertThat(h.divergenceRepo.findAll()).isEmpty();
    }
}
