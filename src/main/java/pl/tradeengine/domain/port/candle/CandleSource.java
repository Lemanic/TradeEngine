package pl.tradeengine.domain.port.candle;

import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Historia świec od dostawcy — do rozgrzewki, uzupełniania dziur i zastępowania niepełnych. */
public interface CandleSource {

    /** Interwały, które dostawca podaje natywnie i którym ufamy co do wyrównania. */
    Set<Timeframe> nativeTimeframes();

    /**
     * Zamknięte świece otwarte w {@code from} albo później, od najstarszej. Świeca jeszcze
     * trwająca nie wchodzi. Dostawca może mieć limit historii — wtedy wynik zaczyna się później
     * niż {@code from}.
     *
     * @throws IllegalArgumentException dla interwału spoza {@link #nativeTimeframes()}
     */
    List<Candle> fetchClosed(Market market, Timeframe timeframe, Instant from);
}
