package pl.tradeengine.domain.model.pairstop;

/** Stan stopu pary w tabeli {@code pair_stop}. Tylko {@code ACTIVE} jest pilnowany. */
public enum PairStopStatus {
    ACTIVE,
    /** Wynik doszedł do poziomu — poszedł alert (etap 0) albo zamknięcie (etap 2). */
    TRIGGERED,
    /** Usunięty komendą {@code /sl off} albo przyciskiem. */
    CANCELLED,
    /** Obie nogi zamknięte poza stopem, np. ręcznie w interfejsie giełdy. */
    ENDED
}
