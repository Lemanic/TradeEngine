package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.WebhookProcessingService;
import pl.tradeengine.domain.model.DivergenceSignal;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.model.candle.ShadowDivergence;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

/**
 * Dywergencje ze świec jako <b>prawdziwe</b> sygnały — po przełączeniu
 * {@code market-data.signals.divergences: HL}. Idą tymi samymi drzwiami co webhook
 * ({@link WebhookProcessingService#recordDivergence}): zapis do {@code divergence_signal}, wszystkie
 * włączone strategie, wyciszenia, przedrostek {@code HL ·}. Webhook {@code /divergence} z TV jest
 * wtedy ignorowany, a alerty cienia wyłączone — inaczej każdy alert HL przyszedłby dwa razy.
 *
 * <p>Świeca zamknięta dawniej niż {@code maxDelay} temu (uzupełnienie po przerwie) zostaje tylko
 * w {@code shadow_divergence}: w {@code divergence_signal} wywołałaby spóźniony alert.
 */
public class LiveDivergences implements ShadowDivergenceService.DivergenceHandler {

    private static final Logger log = LoggerFactory.getLogger(LiveDivergences.class);

    private final WebhookProcessingService signals;
    private final Duration maxDelay;
    private final Clock clock;

    public LiveDivergences(WebhookProcessingService signals, Duration maxDelay, Clock clock) {
        this.signals = signals;
        this.maxDelay = maxDelay;
        this.clock = clock;
    }

    @Override
    public void onDivergence(ShadowDivergence d) {
        Duration age = Duration.between(d.candleCloseTime(), clock.instant());
        if (age.compareTo(maxDelay) > 0) {
            log.info("Dywergencja {} {} {} sprzed {} — tylko w shadow_divergence", d.symbol().code(), d.timeframe(),
                    d.direction(), age);
            return;
        }
        signals.recordDivergence(new DivergenceSignal(null, d.symbol(), d.timeframe(), d.direction(), 1.0,
                d.candleCloseTime().atZone(ZoneOffset.UTC)), SignalSource.HL);
    }
}
