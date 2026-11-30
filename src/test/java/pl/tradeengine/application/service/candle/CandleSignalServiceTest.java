package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.RecordingBiasRepositoryFake.BiasUpdate;
import pl.tradeengine.TestFixtures;
import pl.tradeengine.application.service.WebhookChainHarness;
import pl.tradeengine.domain.event.FvgCreatedEvent;
import pl.tradeengine.domain.event.FvgTouchedEvent;
import pl.tradeengine.domain.event.PriceCandleEvent;
import pl.tradeengine.domain.event.SwingPointDetectedEvent;
import pl.tradeengine.domain.model.BiasStatus;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Momentum, cena i FVG ze swiec przez PRAWDZIWY WebhookProcessingService (WebhookChainHarness:
 * realny lancuch na fake'ach) — te same drzwi co webhook, zrodlo HL.
 */
class CandleSignalServiceTest {

    private static final Symbol BTC = TestFixtures.BTC;
    private static final Instant T0 = Instant.parse("2026-11-20T00:00:00Z");

    private WebhookChainHarness h;
    private CandleSignalService service;

    @BeforeEach
    void setUp() {
        h = WebhookChainHarness.silent();
        service = new CandleSignalService(h.service, false);
    }

    private static Candle candle(Timeframe tf, int i, double o, double hi, double lo, double c) {
        return new Candle(BTC, tf, T0.plus(tf.getDuration().multipliedBy(i)), BigDecimal.valueOf(o),
                BigDecimal.valueOf(hi), BigDecimal.valueOf(lo), BigDecimal.valueOf(c), BigDecimal.ONE);
    }

    /** Fala: cena faluje sinusoidalnie, wiec WaveTrend przecina sie co kilkanascie swiec. */
    private static List<Candle> wave(Timeframe tf, int count) {
        List<Candle> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double mid = 1000 + 50 * Math.sin(i / 4.0);
            out.add(candle(tf, i, mid, mid + 2, mid - 2, mid + 1));
        }
        return out;
    }

    // --- cena ---

    @Test
    void everyClosedM5IsAPriceUpdate_withTheCandlesHighLowClose() {
        service.onClosed(candle(Timeframe.M5, 0, 100, 105, 99, 104));

        PriceCandleEvent event = h.scenario.firstOfType(PriceCandleEvent.class);
        assertThat(event.candle().high()).isEqualByComparingTo("105");
        assertThat(event.candle().low()).isEqualByComparingTo("99");
        assertThat(event.candle().close()).isEqualByComparingTo("104");
        assertThat(event.candle().symbol()).isEqualTo(BTC);
    }

    @Test
    void aPriceUpdateTouchesAZone_atTheCandlesCloseTime_notAtTheWallClock() {
        TestFixtures.saveFvg(h.fvgRepo, Timeframe.H4, Direction.LONG, new BigDecimal("1000"), new BigDecimal("1010"),
                pl.tradeengine.domain.model.FvgStatus.CREATED);
        Candle m5 = candle(Timeframe.M5, 7, 1020, 1021, 1005, 1015);

        service.onClosed(m5);

        FvgTouchedEvent touched = h.scenario.firstOfType(FvgTouchedEvent.class);
        assertThat(touched).isNotNull();
        assertThat(h.fvgRepo.findById(touched.fvgZone().getId()).orElseThrow().getTouchedAt())
                .isEqualTo(m5.closeTime().atZone(ZoneOffset.UTC));
    }

    // --- FVG ---

    private void bullishGapOn(Timeframe tf) {
        service.onClosed(candle(tf, 0, 100, 105, 99, 104));
        service.onClosed(candle(tf, 1, 104, 112, 103, 111));
        service.onClosed(candle(tf, 2, 111, 115, 107, 114));
    }

    @Test
    void aGapOnH1H4OrD1BecomesAZone() {
        for (Timeframe tf : List.of(Timeframe.H1, Timeframe.H4, Timeframe.D1)) {
            setUp();
            bullishGapOn(tf);

            FvgCreatedEvent created = h.scenario.firstOfType(FvgCreatedEvent.class);
            assertThat(created).as(tf.name()).isNotNull();
            assertThat(created.fvgZone().getTimeframe()).isEqualTo(tf);
            assertThat(created.fvgZone().getLowerPrice()).isEqualByComparingTo("105");
            assertThat(created.fvgZone().getUpperPrice()).isEqualByComparingTo("107");
        }
    }

    @Test
    void noZonesOnW1_unlessTheFlagIsOn_becauseTradingViewNeverDeliveredThem() {
        bullishGapOn(Timeframe.W1);
        assertThat(h.scenario.allOfType(FvgCreatedEvent.class)).isEmpty();

        h = WebhookChainHarness.silent();
        service = new CandleSignalService(h.service, true);
        bullishGapOn(Timeframe.W1);
        assertThat(h.scenario.allOfType(FvgCreatedEvent.class)).singleElement()
                .satisfies(e -> assertThat(e.fvgZone().getTimeframe()).isEqualTo(Timeframe.W1));
    }

    @Test
    void noZonesOnTimeframesTheFvgScriptNeverSent() {
        for (Timeframe tf : List.of(Timeframe.M15, Timeframe.M30, Timeframe.H2, Timeframe.H8, Timeframe.H12,
                Timeframe.D2, Timeframe.D3)) {
            bullishGapOn(tf);
        }
        assertThat(h.scenario.allOfType(FvgCreatedEvent.class)).isEmpty();
        assertThat(service.fvgTimeframes()).containsExactlyInAnyOrder(Timeframe.H1, Timeframe.H4, Timeframe.D1);
    }

    // --- momentum ---

    @Test
    void aCrossOnH1IsASwingPoint_withTheRealClosePriceAndTheCandlesCloseTime() {
        List<Candle> wave = wave(Timeframe.H1, 80);

        wave.forEach(service::onClosed);

        List<SwingPointDetectedEvent> swings = h.scenario.allOfType(SwingPointDetectedEvent.class);
        assertThat(swings).isNotEmpty();
        assertThat(h.swingRepo.saved()).hasSameSizeAs(swings);
        SwingPointDetectedEvent first = swings.get(0);
        Candle source = wave.stream().filter(c -> c.closeTime().atZone(ZoneOffset.UTC).equals(first.detectedAt()))
                .findFirst().orElseThrow();
        // z TradingView zawsze bylo 0 — tu prawdziwa cena zamkniecia swiecy przeciecia
        assertThat(first.price()).isEqualByComparingTo(source.close());
        assertThat(first.price()).isNotEqualByComparingTo("0");
        assertThat(swings).extracting(SwingPointDetectedEvent::type).containsOnly("SWING_LOW", "SWING_HIGH");
        assertThat(swings).extracting(SwingPointDetectedEvent::type).contains("SWING_LOW", "SWING_HIGH");
    }

    @Test
    void aCrossOnD1OrW1SetsTheBias_insteadOfASwingPoint() {
        wave(Timeframe.D1, 80).forEach(service::onClosed);
        wave(Timeframe.W1, 80).forEach(service::onClosed);

        assertThat(h.scenario.allOfType(SwingPointDetectedEvent.class)).isEmpty();
        assertThat(h.biasRepo.updates()).isNotEmpty()
                .extracting(BiasUpdate::timeframe).containsOnly(Timeframe.D1, Timeframe.W1);
        assertThat(h.biasRepo.updates()).extracting(BiasUpdate::status)
                .contains(BiasStatus.BULLISH, BiasStatus.BEARISH);
    }

    @Test
    void momentumOnlyOnTheTimeframesTradingViewSentIt() {
        for (Timeframe tf : List.of(Timeframe.M15, Timeframe.M30, Timeframe.H2, Timeframe.H8, Timeframe.H12,
                Timeframe.D2, Timeframe.D3)) {
            wave(tf, 80).forEach(service::onClosed);
        }
        assertThat(h.scenario.allOfType(SwingPointDetectedEvent.class)).isEmpty();
        assertThat(h.biasRepo.updates()).isEmpty();
        assertThat(CandleSignalService.MOMENTUM_TIMEFRAMES)
                .containsExactlyInAnyOrder(Timeframe.H1, Timeframe.H4, Timeframe.D1, Timeframe.W1);
    }

    // --- rozgrzewka, duplikaty, zrodlo ---

    @Test
    void theWarmUpBuildsStateWithoutSendingAnything() {
        service.warmUp(BTC, Timeframe.H1, wave(Timeframe.H1, 80));
        service.warmUp(BTC, Timeframe.D1, wave(Timeframe.D1, 80));

        assertThat(h.scenario.seen()).isEmpty();
        assertThat(h.swingRepo.saved()).isEmpty();
        assertThat(h.biasRepo.updates()).isEmpty();
    }

    @Test
    void afterTheWarmUpTheNextCandleContinuesTheSameState() {
        List<Candle> wave = wave(Timeframe.H1, 120);
        WebhookChainHarness reference = WebhookChainHarness.silent();
        CandleSignalService continuous = new CandleSignalService(reference.service, false);
        wave.forEach(continuous::onClosed);

        service.warmUp(BTC, Timeframe.H1, wave.subList(0, 60));
        wave.subList(60, 120).forEach(service::onClosed);

        // te same szczyty i dolki po 60. swiecy co przy liczeniu od poczatku
        List<Instant> fromWarm = h.swingRepo.saved().stream().map(s -> s.detectedAt().toInstant()).toList();
        List<Instant> fromStart = reference.swingRepo.saved().stream().map(s -> s.detectedAt().toInstant())
                .filter(t -> !t.isBefore(wave.get(60).closeTime())).toList();
        assertThat(fromWarm).isEqualTo(fromStart).isNotEmpty();
    }

    @Test
    void aCandleSeenTwiceIsIgnored() {
        Candle a = candle(Timeframe.H1, 0, 100, 105, 99, 104);
        Candle b = candle(Timeframe.H1, 1, 104, 112, 103, 111);
        Candle c = candle(Timeframe.H1, 2, 111, 115, 107, 114);

        for (Candle x : List.of(a, a, b, b, a, c, c)) {
            service.onClosed(x);
        }

        assertThat(h.scenario.allOfType(FvgCreatedEvent.class)).hasSize(1);
    }

    @Test
    void everyAlertTheseSignalsCauseIsLabelledHyperliquid() {
        h = WebhookChainHarness.returningAlerts(TestFixtures.alert(WebhookChainHarness.SCENARIO_NAME));
        service = new CandleSignalService(h.service, false);

        service.onClosed(candle(Timeframe.M5, 0, 100, 105, 99, 104));
        wave(Timeframe.H1, 80).forEach(service::onClosed);

        assertThat(h.publisher.allAlerts()).isNotEmpty()
                .allSatisfy(a -> assertThat(a.getDescription()).startsWith("HL · "));
    }

    @Test
    void timestampsComeFromTheCandle_soAReplayedGapKeepsItsOwnTime() {
        Candle late = candle(Timeframe.M5, 3, 100, 105, 99, 104);

        service.onClosed(late);

        assertThat(h.scenario.firstOfType(PriceCandleEvent.class).candle().closeTime())
                .isEqualTo(late.closeTime().atZone(ZoneOffset.UTC));
        assertThat(Duration.between(late.closeTime(), Instant.now()).toDays()).isPositive();
    }
}
