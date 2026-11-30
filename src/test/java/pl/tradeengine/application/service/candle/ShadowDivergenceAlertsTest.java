package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeAlertPublisher;
import pl.tradeengine.application.service.AlertDispatchService;
import pl.tradeengine.application.service.InMemoryAlertMuteRepository;
import pl.tradeengine.domain.model.AlertMute;
import pl.tradeengine.domain.model.AlertToSend;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.scenario.DoubleDivergenceScenario;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Alerty HL: ta sama strategia co dla TV (prawdziwy DoubleDivergenceScenario na dywergencjach
 * z cienia), te same wyciszenia (prawdziwy AlertDispatchService), przedrostek "HL · ".
 */
class ShadowDivergenceAlertsTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant NOW = Instant.parse("2026-11-28T16:00:05Z");
    private static final Set<Timeframe> DEFAULT_ALERT_TFS = EnumSet.of(Timeframe.H1, Timeframe.H2, Timeframe.H4,
            Timeframe.H8, Timeframe.H12, Timeframe.D1, Timeframe.D2, Timeframe.D3, Timeframe.W1);

    private MutableClock clock;
    private InMemoryShadowDivergenceRepository repository;
    private FakeAlertPublisher publisher;
    private InMemoryAlertMuteRepository mutes;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        repository = new InMemoryShadowDivergenceRepository();
        publisher = new FakeAlertPublisher();
        mutes = new InMemoryAlertMuteRepository();
    }

    private ShadowDivergenceAlerts alerts(Predicate<Timeframe> enabled, Set<Timeframe> alertTfs) {
        return new ShadowDivergenceAlerts(new DoubleDivergenceScenario(new ShadowDivergenceSignals(repository)),
                new AlertDispatchService(publisher, mutes), enabled, alertTfs, Duration.ofMinutes(15), clock);
    }

    private ShadowDivergenceAlerts alerts() {
        return alerts(tf -> true, DEFAULT_ALERT_TFS);
    }

    /** Zapisuje dywergencje (jak ShadowDivergenceService) i oddaje ja alertom. */
    private void divergence(ShadowDivergenceAlerts alerts, Timeframe tf, Direction direction, Instant close) {
        ShadowDivergence saved = repository.save(new ShadowDivergence(null, BTC, tf, direction, close,
                close.minus(tf.getDuration().multipliedBy(2)), -30, -50, 100, 105, clock.instant()));
        alerts.onDivergence(saved);
    }

    @Test
    void aSingleDivergenceFromH8UpIsAnAlert_labelledAsHyperliquid() {
        divergence(alerts(), Timeframe.H8, Direction.SHORT, Instant.parse("2026-11-28T16:00:00Z"));

        assertThat(publisher.allAlerts()).singleElement().satisfies(a -> {
            assertThat(a.getDescription()).startsWith("HL · SingleDiv | BTCUSD | SHORT | TF H8");
            assertThat(a.getScenarioName()).isEqualTo("DOUBLE_DIVERGENCE_STRATEGY");
            assertThat(a.getSymbol()).isEqualTo(BTC);
            assertThat(a.getTimeframe()).isEqualTo(Timeframe.H8);
            assertThat(a.getTimestamp().toInstant()).isEqualTo(Instant.parse("2026-11-28T16:00:00Z"));
        });
    }

    @Test
    void onH1ItNeedsAPair_exactlyLikeTheTradingViewSide() {
        ShadowDivergenceAlerts alerts = alerts();

        divergence(alerts, Timeframe.H1, Direction.LONG, Instant.parse("2026-11-28T13:00:00Z"));
        assertThat(publisher.allAlerts()).isEmpty();

        divergence(alerts, Timeframe.H1, Direction.LONG, Instant.parse("2026-11-28T16:00:00Z"));
        assertThat(publisher.allAlerts()).singleElement()
                .satisfies(a -> assertThat(a.getDescription()).startsWith("HL · DoubleDiv |").contains("| x2"));
    }

    @Test
    void anOppositeDirectionIsNotAPair() {
        ShadowDivergenceAlerts alerts = alerts();

        divergence(alerts, Timeframe.H1, Direction.SHORT, Instant.parse("2026-11-28T13:00:00Z"));
        divergence(alerts, Timeframe.H1, Direction.LONG, Instant.parse("2026-11-28T16:00:00Z"));

        assertThat(publisher.allAlerts()).isEmpty();
    }

    @Test
    void theStrategyWindowIsThirtyFiveCandlesOfTheDivergencesOwnTimeframe() {
        // 35 swiec H1 = 35 h: para sprzed 36 h juz sie nie liczy, sprzed 34 h tak.
        ShadowDivergenceAlerts alerts = alerts();
        Instant now = Instant.parse("2026-11-28T16:00:00Z");

        divergence(alerts, Timeframe.H1, Direction.LONG, now.minus(Duration.ofHours(36)));
        divergence(alerts, Timeframe.H1, Direction.LONG, now);
        assertThat(publisher.allAlerts()).isEmpty();

        divergence(alerts, Timeframe.H1, Direction.SHORT, now.minus(Duration.ofHours(34)));
        divergence(alerts, Timeframe.H1, Direction.SHORT, now);
        assertThat(publisher.allAlerts()).singleElement()
                .satisfies(a -> assertThat(a.getDirection()).isEqualTo(Direction.SHORT));
    }

    @Test
    void noAlertOnATimeframeOutsideTheAlertList_butM15AndM30AreOutByDefault() {
        ShadowDivergenceAlerts alerts = alerts();

        divergence(alerts, Timeframe.M15, Direction.LONG, Instant.parse("2026-11-28T15:45:00Z"));
        divergence(alerts, Timeframe.M15, Direction.LONG, Instant.parse("2026-11-28T16:00:00Z"));
        divergence(alerts, Timeframe.M30, Direction.LONG, Instant.parse("2026-11-28T15:30:00Z"));
        divergence(alerts, Timeframe.M30, Direction.LONG, Instant.parse("2026-11-28T16:00:00Z"));

        assertThat(publisher.allAlerts()).isEmpty();
        assertThat(DEFAULT_ALERT_TFS).isEqualTo(new pl.tradeengine.config.MarketDataProperties.Shadow().getAlertTimeframes());
    }

    @Test
    void noAlertWhenTheStrategyIsOffForThatTimeframeInAppStrategies() {
        ShadowDivergenceAlerts alerts = alerts(tf -> tf != Timeframe.H8, DEFAULT_ALERT_TFS);
        Instant midnight = Instant.parse("2026-11-29T00:00:00Z");  // zamyka H8 i H12 naraz
        clock.set(midnight.plusSeconds(5));

        divergence(alerts, Timeframe.H8, Direction.LONG, midnight);
        divergence(alerts, Timeframe.H12, Direction.LONG, midnight);

        assertThat(publisher.allAlerts()).extracting(AlertToSend::getTimeframe).containsExactly(Timeframe.H12);
    }

    @Test
    void noAlertForACandleThatClosedLongAgo_butTheDivergenceIsStillStored() {
        // uzupelnienie po przerwie: swieca sprzed 2 godzin nie moze dac alertu teraz
        ShadowDivergenceAlerts alerts = alerts();

        divergence(alerts, Timeframe.H8, Direction.LONG, NOW.minus(Duration.ofHours(2)));
        assertThat(publisher.allAlerts()).isEmpty();
        assertThat(repository.all()).hasSize(1);

        divergence(alerts, Timeframe.H12, Direction.LONG, NOW.minus(Duration.ofMinutes(14)));
        assertThat(publisher.allAlerts()).hasSize(1);
    }

    @Test
    void aMutedPairIsSilencedOnTheHyperliquidSideToo() {
        mutes.save(new AlertMute("DOUBLE_DIVERGENCE_STRATEGY", BTC, null, NOW, "test"));

        divergence(alerts(), Timeframe.H8, Direction.LONG, Instant.parse("2026-11-28T16:00:00Z"));

        assertThat(publisher.allAlerts()).isEmpty();
    }

    @Test
    void aTimeframeMuteSilencesOnlyThatTimeframe() {
        mutes.save(new AlertMute("DOUBLE_DIVERGENCE_STRATEGY", BTC, Timeframe.H8, NOW, "test"));
        ShadowDivergenceAlerts alerts = alerts();
        Instant midnight = Instant.parse("2026-11-29T00:00:00Z");
        clock.set(midnight.plusSeconds(5));

        divergence(alerts, Timeframe.H8, Direction.LONG, midnight);
        divergence(alerts, Timeframe.H12, Direction.LONG, midnight);

        assertThat(publisher.allAlerts()).extracting(AlertToSend::getTimeframe).containsExactly(Timeframe.H12);
    }

    @Test
    void theNewDayLongTimeframesGetAlertsToo() {
        ShadowDivergenceAlerts alerts = alerts();
        Instant midnight = Instant.parse("2026-11-28T00:00:00Z");
        clock.set(midnight.plusSeconds(5));

        divergence(alerts, Timeframe.D2, Direction.LONG, midnight);
        divergence(alerts, Timeframe.D3, Direction.SHORT, midnight);
        divergence(alerts, Timeframe.W1, Direction.LONG, midnight);

        assertThat(publisher.allAlerts()).extracting(AlertToSend::getTimeframe)
                .containsExactly(Timeframe.D2, Timeframe.D3, Timeframe.W1);
    }
}
