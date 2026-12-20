package pl.tradeengine.adapter.outbound.hyperliquid;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Liczby w zleceniu: napisy dziesiętne bez zer na końcu ({@code "1000.5"}, {@code "48615"}, {@code "0.00431"}) —
 * jak {@code float_to_wire} w SDK. Inny zapis tej samej liczby ({@code "1000.50"}) to inne bajty msgpack, więc
 * inny podpis; giełda liczy hash z akcji po swojemu i odrzuca zlecenie.
 *
 * <p>Reguły ceny perp z dokumentacji Hyperliquid: najwyżej 5 cyfr znaczących i {@code 6 − szDecimals} miejsc po
 * przecinku; cena całkowita jest dozwolona zawsze (BTC 104 250 ma 6 cyfr i jest poprawne).
 */
public final class HyperliquidWire {

    private static final int PERP_MAX_DECIMALS = 6;
    private static final int MAX_SIGNIFICANT = 5;

    private HyperliquidWire() {
    }

    /** Cena zaokrąglona do tego, co giełda przyjmie, w stronę podaną przez {@code rounding}. */
    public static BigDecimal price(BigDecimal price, int szDecimals, RoundingMode rounding) {
        if (price.signum() <= 0) {
            throw new IllegalArgumentException("Cena musi byc dodatnia: " + price);
        }
        // Jedno zaokrąglenie, do najmniejszej z dozwolonych skal — dwa po kolei (5 cyfr, potem miejsca) potrafią
        // przesunąć cenę o jeden krok: 0,004123456 → 0,0041235 → 0,004124 zamiast 0,004123.
        int digitsBeforePoint = price.precision() - price.scale();
        int significantScale = MAX_SIGNIFICANT - digitsBeforePoint;   // ≤ 0 przy ≥ 5 cyfrach przed przecinkiem
        // Liczba z ≥ 5 cyframi przed przecinkiem: dozwolona jako całkowita, ucinanie do 5 cyfr zmieniłoby ją o tysiące.
        int scale = Math.max(0, Math.min(significantScale, PERP_MAX_DECIMALS - szDecimals));
        return price.setScale(scale, rounding).stripTrailingZeros();
    }

    /** Wielkość ucięta do {@code szDecimals} miejsc — w dół, żeby zamknięcie nigdy nie było większe od pozycji. */
    public static BigDecimal size(BigDecimal size, int szDecimals) {
        return size.abs().setScale(szDecimals, RoundingMode.DOWN).stripTrailingZeros();
    }

    public static String toWire(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.signum() == 0 ? "0" : stripped.toPlainString();
    }
}
