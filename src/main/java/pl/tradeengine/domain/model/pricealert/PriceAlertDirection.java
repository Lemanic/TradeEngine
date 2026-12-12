package pl.tradeengine.domain.model.pricealert;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Z której strony cena ma dojść do poziomu. Ustalana przy tworzeniu z bieżącej ceny, nie podawana
 * przez użytkownika: poziom nad ceną znaczy „czekam na wzrost”, pod ceną — „czekam na spadek”.
 */
public enum PriceAlertDirection {

    /** Poziom nad ceną z chwili utworzenia — alert, gdy cena dojdzie do niego od dołu. */
    ABOVE("↑"),
    /** Poziom pod ceną z chwili utworzenia — alert, gdy cena dojdzie do niego od góry. */
    BELOW("↓");

    private final String arrow;

    PriceAlertDirection(String arrow) {
        this.arrow = arrow;
    }

    public String arrow() {
        return arrow;
    }

    /** Kierunek dla poziomu względem bieżącej ceny; pusty, gdy cena stoi dokładnie na poziomie. */
    public static Optional<PriceAlertDirection> of(BigDecimal target, BigDecimal current) {
        int cmp = target.compareTo(current);
        if (cmp == 0) {
            return Optional.empty();
        }
        return Optional.of(cmp > 0 ? ABOVE : BELOW);
    }

    /** Czy ta cena dotknęła poziomu albo go przecięła — równość się liczy. */
    public boolean reachedBy(BigDecimal price, BigDecimal target) {
        return this == ABOVE ? price.compareTo(target) >= 0 : price.compareTo(target) <= 0;
    }
}
