package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.candle.Candle;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pamięta trwającą świecę M5 każdego rynku i decyduje, kiedy jest zamknięta.
 *
 * <p>Dwie drogi zamknięcia, bo Hyperliquid nie wysyła nic na granicy świecy:
 * <ul>
 *     <li><b>zegarem</b> — {@link #closeDue}: {@code grace} po końcu świecy jej ostatni stan jest
 *     ostateczny. Sprawdzone 2026-11-28 na nagraniu: ostatnia aktualizacja świecy 14:30 była
 *     identyczna z {@code candleSnapshot} na BTC, {@code xyz:XYZ100}, kFLOKI i TRB. {@code grace}
 *     łapie transakcję z ostatniej milisekundy, której aktualizacja dociera chwilę po granicy;</li>
 *     <li><b>przejściem</b> — {@link #onUpdate}: aktualizacja nowej świecy domyka poprzednią, jeśli
 *     zegar jeszcze tego nie zrobił.</li>
 * </ul>
 *
 * <p>Aktualizacja świecy już oddanej (spóźniona ponad {@code grace}) jest pomijana i liczona —
 * rosnący licznik w logu znaczy, że {@code grace} jest za krótkie.
 *
 * <p>Nie jest bezpieczny wątkowo — karmiony z jednego wątku.
 */
public class CandleStreamTracker {

    private static final Logger log = LoggerFactory.getLogger(CandleStreamTracker.class);

    private final Duration grace;
    private final Map<Symbol, Candle> current = new HashMap<>();
    private final Map<Symbol, Instant> lastHandedOver = new HashMap<>();
    private long lateUpdates;

    public CandleStreamTracker(Duration grace) {
        this.grace = grace;
    }

    /** Przyjmuje aktualizację; zwraca świecę, którą ta aktualizacja domknęła, jeśli taka jest. */
    public Optional<Candle> onUpdate(Candle update) {
        Symbol symbol = update.symbol();
        Instant handedOver = lastHandedOver.get(symbol);
        if (handedOver != null && !update.openTime().isAfter(handedOver)) {
            lateUpdates++;
            log.warn("Spozniona aktualizacja {} {} — swieca juz zamknieta (lacznie {})",
                    symbol.code(), update.openTime(), lateUpdates);
            return Optional.empty();
        }
        Candle previous = current.get(symbol);
        if (previous != null && update.openTime().isBefore(previous.openTime())) {
            lateUpdates++;
            return Optional.empty();
        }
        current.put(symbol, update);
        if (previous == null || previous.openTime().equals(update.openTime())) {
            return Optional.empty();
        }
        lastHandedOver.put(symbol, previous.openTime());
        return Optional.of(previous);
    }

    /** Oddaje świece, których koniec minął co najmniej {@code grace} temu. */
    public List<Candle> closeDue(Instant now) {
        List<Candle> due = new ArrayList<>();
        Iterator<Map.Entry<Symbol, Candle>> it = current.entrySet().iterator();
        while (it.hasNext()) {
            Candle candle = it.next().getValue();
            if (!now.isBefore(candle.closeTime().plus(grace))) {
                due.add(candle);
                lastHandedOver.put(candle.symbol(), candle.openTime());
                it.remove();
            }
        }
        return due;
    }

    /** Porzuca trwające świece — po zerwaniu połączenia ich stan jest niepełny. */
    public void clear() {
        current.clear();
    }

    long lateUpdates() {
        return lateUpdates;
    }
}
