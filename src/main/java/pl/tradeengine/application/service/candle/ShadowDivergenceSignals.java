package pl.tradeengine.application.service.candle;

import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.DivergenceSignal;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.port.DivergenceRepository;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * {@code shadow_divergence} widziane jako {@link DivergenceRepository} — żeby druga instancja
 * {@code DoubleDivergenceScenario} szukała pary w dywergencjach z Hyperliquid tym samym kodem, co
 * pierwsza w dywergencjach z TV.
 *
 * <p><b>Celowo nie jest beanem</b>: drugi bean typu {@link DivergenceRepository} rozjechałby
 * wstrzykiwanie w całej aplikacji. Scenariusz używa wyłącznie {@link #findAllByDirectionSince};
 * reszta metod rzuca wyjątek, żeby nowe użycie wyszło w testach, a nie po cichu na prodzie.
 */
public class ShadowDivergenceSignals implements DivergenceRepository {

    private final ShadowDivergenceRepository repository;

    public ShadowDivergenceSignals(ShadowDivergenceRepository repository) {
        this.repository = repository;
    }

    /** Dywergencja z cienia jako sygnał strategii: wykryta w chwili zamknięcia świecy. */
    public static DivergenceSignal toSignal(ShadowDivergence divergence) {
        return new DivergenceSignal(divergence.id(), divergence.symbol(), divergence.timeframe(),
                divergence.direction(), 1.0, divergence.candleCloseTime().atZone(ZoneOffset.UTC));
    }

    @Override
    public List<DivergenceSignal> findAllByDirectionSince(Symbol symbol, Timeframe timeframe, Direction direction,
                                                          ZonedDateTime since) {
        return repository.findByDirectionSince(symbol, timeframe, direction, since.toInstant()).stream()
                .map(ShadowDivergenceSignals::toSignal)
                .toList();
    }

    @Override
    public DivergenceSignal save(DivergenceSignal signal) {
        throw new UnsupportedOperationException("dywergencje z cienia zapisuje ShadowDivergenceService");
    }

    @Override
    public Optional<DivergenceSignal> findMostRecent(Symbol symbol, Timeframe timeframe, ZonedDateTime since) {
        throw new UnsupportedOperationException("nieużywane przez DoubleDivergenceScenario");
    }

    @Override
    public Optional<DivergenceSignal> findMostRecentByDirection(Symbol symbol, Timeframe timeframe,
                                                                Direction direction, ZonedDateTime since) {
        throw new UnsupportedOperationException("nieużywane przez DoubleDivergenceScenario");
    }

    @Override
    public List<DivergenceSignal> findAll() {
        throw new UnsupportedOperationException("nieużywane przez DoubleDivergenceScenario");
    }
}
