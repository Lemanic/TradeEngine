package pl.tradeengine.application.service.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.candle.Candle;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ostatnia trwająca świeca M5 każdego rynku ze strumienia — świeża cena dla API rynku, bez
 * czekania na zamknięcie świecy. Pisze wątek zbierania świec, czytają wątki HTTP.
 *
 * <p>Pusta, gdy zbieranie świec jest wyłączone (dev, testy): czytający schodzą wtedy na świece
 * z bazy.
 */
public class LiveCandles {

    /**
     * @param observedAt kiedy ta cena była aktualna: chwila odbioru, ale nie później niż koniec
     *                   świecy — świeca wysłana ponownie po zerwaniu połączenia nie jest świeżą ceną
     */
    public record Live(Candle candle, Instant observedAt) {
    }

    private final Clock clock;
    private final Map<Symbol, Live> latest = new ConcurrentHashMap<>();

    public LiveCandles(Clock clock) {
        this.clock = clock;
    }

    public void onLiveUpdate(Candle update) {
        Instant now = clock.instant();
        Instant observedAt = now.isAfter(update.closeTime()) ? update.closeTime() : now;
        Live candidate = new Live(update, observedAt);
        // Starsza świeca (spóźniona po ponownym połączeniu) nie zastępuje nowszej.
        latest.merge(update.symbol(), candidate,
                (old, incoming) -> incoming.candle().openTime().isBefore(old.candle().openTime()) ? old : incoming);
    }

    public Optional<Live> latest(Symbol symbol) {
        return Optional.ofNullable(latest.get(symbol));
    }
}
