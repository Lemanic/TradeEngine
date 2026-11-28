package pl.tradeengine.domain.port.candle;

import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;

import java.util.List;

/**
 * Strumień trwających świec M5 na żywo. Każda aktualizacja niesie <em>pełny</em> stan świecy od
 * jej otwarcia (OHLCV), nie przyrost — wystarczy pamiętać ostatnią.
 *
 * <p>Strumień nie mówi, kiedy świeca się zamknęła: Hyperliquid nie wysyła nic na granicy, nowa
 * świeca pojawia się dopiero z pierwszą transakcją (na rzadko handlowanych rynkach dziesiątki
 * sekund później). Zamykanie należy do wywołującego.
 */
public interface CandleStream {

    /** Wywoływany z wątku strumienia; implementacja ma szybko oddać sterowanie. */
    interface Listener {

        void onUpdate(Candle update);

        /** Połączenie (także ponowne) i subskrypcje wysłane. */
        void onConnected();

        /**
         * Połączenie zerwane. Trwające świece trzeba porzucić: aktualizacje z czasu przerwy nie
         * przyjdą, więc zamknięcie ich zegarem zapisałoby nieaktualny stan.
         */
        void onDisconnected();
    }

    /** Łączy się i subskrybuje rynki; po zerwaniu łączy się ponownie sam, aż do {@link #close()}. */
    void connect(List<Market> markets, Listener listener);

    void close();
}
