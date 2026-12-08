package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;

import java.util.List;

/**
 * Kilku odbiorców tej samej świecy — dywergencje i momentum/cena/FVG. Każdy dostaje świecę
 * niezależnie: błąd jednego nie może zatrzymać drugiego (dywergencja nie przepadnie dlatego, że
 * zawiodło dotknięcie strefy).
 */
public class CompositeClosedCandleListener implements ClosedCandleListener {

    private static final Logger log = LoggerFactory.getLogger(CompositeClosedCandleListener.class);

    private final List<ClosedCandleListener> listeners;

    public CompositeClosedCandleListener(List<ClosedCandleListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        for (ClosedCandleListener listener : listeners) {
            try {
                listener.warmUp(symbol, timeframe, history);
            } catch (RuntimeException e) {
                log.error("{}: rozgrzewka {} {} nie udala sie: {}", listener.getClass().getSimpleName(),
                        symbol.code(), timeframe, e.toString(), e);
            }
        }
    }

    @Override
    public void onClosed(Candle candle) {
        for (ClosedCandleListener listener : listeners) {
            try {
                listener.onClosed(candle);
            } catch (RuntimeException e) {
                log.error("{}: {} {} {} nie przetworzona: {}", listener.getClass().getSimpleName(),
                        candle.symbol().code(), candle.timeframe(), candle.openTime(), e.toString(), e);
            }
        }
    }

    /** Odbiorcy w kolejności wywołania — do sprawdzenia złożenia w {@code MarketDataConfigTest}. */
    public List<ClosedCandleListener> listeners() {
        return listeners;
    }
}
