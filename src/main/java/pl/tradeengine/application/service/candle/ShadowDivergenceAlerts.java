package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.AlertDispatchService;
import pl.tradeengine.domain.event.DivergenceDetectedEvent;
import pl.tradeengine.domain.model.AlertToSend;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.scenario.Scenario;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Alerty z Hyperliquid wysyłane obok alertów z TradingView — żeby na żywo było widać, czy się
 * nakładają. Każda wiadomość dostaje przedrostek {@link #PREFIX}.
 *
 * <p>Alert z Hyperliquid przechodzi przez <b>tę samą strategię</b> co alert z TV (druga instancja
 * {@code DoubleDivergenceScenario} na {@link ShadowDivergenceSignals}): para na M15–H4, pojedyncza
 * od H8. Inaczej porównywałoby się surowe dywergencje z alertami strategii.
 *
 * <p>Wysyłka idzie przez {@link AlertDispatchService}, więc wyciszenia działają tak samo:
 * {@code scenarioName} zostaje {@code DOUBLE_DIVERGENCE_STRATEGY}, a para wyciszona na dashboardzie
 * milknie po obu stronach.
 *
 * <p>Nie wysyła, gdy: interwał jest poza {@code alertTimeframes}; strategia jest wyłączona albo nie
 * ma tego interwału w {@code app.strategies} (ta sama decyzja co dla TV); świeca zamknęła się dawniej
 * niż {@code maxDelay} temu — po dłuższej przerwie uzupełnione świece nie mogą zasypać Telegrama
 * starymi alertami.
 */
public class ShadowDivergenceAlerts {

    private static final Logger log = LoggerFactory.getLogger(ShadowDivergenceAlerts.class);

    public static final String PREFIX = "HL · ";

    private final Scenario strategy;
    private final AlertDispatchService dispatchService;
    private final Predicate<Timeframe> strategyEnabledFor;
    private final Set<Timeframe> alertTimeframes;
    private final Duration maxDelay;
    private final Clock clock;

    public ShadowDivergenceAlerts(Scenario strategy, AlertDispatchService dispatchService,
                                  Predicate<Timeframe> strategyEnabledFor, Set<Timeframe> alertTimeframes,
                                  Duration maxDelay, Clock clock) {
        this.strategy = strategy;
        this.dispatchService = dispatchService;
        this.strategyEnabledFor = strategyEnabledFor;
        this.alertTimeframes = Set.copyOf(alertTimeframes);
        this.maxDelay = maxDelay;
        this.clock = clock;
    }

    /** Wywoływane po zapisaniu dywergencji — strategia widzi ją już w swoim oknie. */
    public void onDivergence(ShadowDivergence divergence) {
        Timeframe tf = divergence.timeframe();
        if (!alertTimeframes.contains(tf) || !strategyEnabledFor.test(tf)) {
            return;
        }
        Duration age = Duration.between(divergence.candleCloseTime(), clock.instant());
        if (age.compareTo(maxDelay) > 0) {
            log.info("Pomijam alert HL {} {} {} — swieca zamknieta {} temu", divergence.symbol().code(), tf,
                    divergence.direction(), age);
            return;
        }
        List<AlertToSend> alerts = strategy.onEvent(new DivergenceDetectedEvent(ShadowDivergenceSignals.toSignal(divergence)));
        if (alerts.isEmpty()) {
            return;
        }
        dispatchService.dispatch(alerts.stream().map(ShadowDivergenceAlerts::labelled).toList());
    }

    private static AlertToSend labelled(AlertToSend alert) {
        return new AlertToSend(alert.getSymbol(), alert.getDirection(), alert.getScenarioName(), alert.getTimeframe(),
                alert.getEntryPrice(), alert.getStopLoss(), alert.getTakeProfit(), PREFIX + alert.getDescription(),
                alert.getTimestamp());
    }
}
