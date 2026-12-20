package pl.tradeengine.domain.port.pairstop;

import pl.tradeengine.domain.model.pairstop.PairStop;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * Stopy par z historią zmian poziomu. Najwyżej jeden aktywny naraz — na subkoncie gram jedną parę.
 * Zakończone zostają w tabeli; każde założenie i przesunięcie to wiersz historii z wynikiem z tej
 * chwili, do dziennika zagrań.
 */
public interface PairStopRepository {

    Optional<PairStop> findActive();

    /** Zakłada aktywny stop i zapisuje w historii pierwszy poziom (bez poprzedniego). */
    PairStop create(BigDecimal level, String longCoin, String shortCoin, BigDecimal pnl, Instant at);

    /** Zmienia poziom aktywnego stopu i zapisuje przesunięcie w historii. */
    void changeLevel(long id, BigDecimal from, BigDecimal to, BigDecimal pnl, Instant at);

    /** Kończy stop; {@code pnl} — wynik w chwili końca, {@code null}, gdy nieznany. */
    void close(long id, PairStopStatus status, Instant at, BigDecimal pnl);
}
