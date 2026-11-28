package pl.tradeengine.domain.port.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.util.List;

/**
 * Odbiorca zamkniętych świec ze zbierania — tu wpinają się wskaźniki liczone na żywo.
 *
 * <p>Dwie drogi, bo restart nie może niczego powtórzyć:
 * <ul>
 *     <li>{@link #warmUp} — historia z bazy po rozgrzewce rynku, od najstarszej. Tylko buduje stan,
 *     <b>nic nie emituje</b>, także dla świec zamkniętych, gdy aplikacja nie działała;</li>
 *     <li>{@link #onClosed} — każda świeca zamknięta później, raz, w kolejności czasu dla danego
 *     rynku i interwału. Może przyjść z opóźnieniem (uzupełnianie dziury po zerwaniu strumienia).</li>
 * </ul>
 */
public interface ClosedCandleListener {

    ClosedCandleListener NONE = new ClosedCandleListener() {
        @Override
        public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        }

        @Override
        public void onClosed(Candle candle) {
        }
    };

    void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history);

    void onClosed(Candle candle);
}
