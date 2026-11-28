package pl.tradeengine.domain.port.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Zamknięte świece, zapisywane w chwili zamknięcia — natywne z rozgrzewki i złożone z M5 w pracy
 * ciągłej. Kluczem jest {@code (symbol, timeframe, openTime)}.
 */
public interface CandleRepository {

    /**
     * Zapisuje świece; ta sama świeca zapisana drugi raz <em>nadpisuje</em> poprzednią. Restart i
     * uzupełnianie dziur mogą więc zapisywać bez sprawdzania, co już jest.
     */
    void saveAll(List<Candle> candles);

    /** Otwarcie najpóźniejszej zapisanej świecy albo puste, gdy nie ma żadnej. */
    Optional<Instant> latestOpenTime(Symbol symbol, Timeframe timeframe);

    /** Otwarcie najwcześniejszej zapisanej świecy — mówi, od kiedy M5 w bazie da się składać. */
    Optional<Instant> earliestOpenTime(Symbol symbol, Timeframe timeframe);

    /** Świece otwarte w {@code from} albo później, od najstarszej. */
    List<Candle> findFrom(Symbol symbol, Timeframe timeframe, Instant from);

    /** Usuwa świece danego interwału otwarte przed {@code cutoff}; zwraca liczbę usuniętych. */
    int deleteOlderThan(Timeframe timeframe, Instant cutoff);
}
