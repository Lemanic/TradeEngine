package pl.tradeengine.domain.model.pricealert;

/** Alert jest obserwowany tylko jako {@code ACTIVE}; dwa pozostałe stany są końcowe. */
public enum PriceAlertStatus {
    ACTIVE,
    /** Cena dotknęła poziomu i poszła wiadomość. */
    TRIGGERED,
    /** Usunięty przez użytkownika ({@code /del}) przed odpaleniem. */
    CANCELLED
}
