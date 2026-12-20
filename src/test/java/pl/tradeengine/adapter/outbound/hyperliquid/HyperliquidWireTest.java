package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ceny i wielkości w zapisie, który giełda przyjmuje (5 cyfr znaczących, 6 − szDecimals miejsc, całkowite zawsze). */
class HyperliquidWireTest {

    private static String price(String price, int szDecimals, RoundingMode rounding) {
        return HyperliquidWire.toWire(HyperliquidWire.price(new BigDecimal(price), szDecimals, rounding));
    }

    @Test
    void fiveSignificantDigits() {
        assertThat(price("1556.49", 4, RoundingMode.HALF_UP)).isEqualTo("1556.5");
        assertThat(price("1556.44", 4, RoundingMode.DOWN)).isEqualTo("1556.4");
        assertThat(price("1556.41", 4, RoundingMode.UP)).isEqualTo("1556.5");
    }

    @Test
    void integerPricesAreAlwaysAllowed_evenWithMoreThanFiveDigits() {
        assertThat(price("104250.7", 5, RoundingMode.DOWN)).isEqualTo("104250");
        assertThat(price("46331.5", 5, RoundingMode.HALF_UP)).isEqualTo("46332");
    }

    @Test
    void decimalsCappedBySzDecimals() {
        // SOL: szDecimals 2 → najwyżej 4 miejsca, choć 5 cyfr znaczących dałoby 5.
        assertThat(price("1.23456", 2, RoundingMode.DOWN)).isEqualTo("1.2345");
        assertThat(price("0.0123456", 2, RoundingMode.DOWN)).isEqualTo("0.0123");
        // szDecimals 0 (np. kPEPE): 6 miejsc.
        assertThat(price("0.004123456", 0, RoundingMode.HALF_UP)).isEqualTo("0.004123");
    }

    @Test
    void noTrailingZeros() {
        assertThat(price("1000.50", 4, RoundingMode.HALF_UP)).isEqualTo("1000.5");
        assertThat(price("2000.00", 4, RoundingMode.HALF_UP)).isEqualTo("2000");
        assertThat(HyperliquidWire.toWire(new BigDecimal("0.004310"))).isEqualTo("0.00431");
        assertThat(HyperliquidWire.toWire(new BigDecimal("0.000"))).isEqualTo("0");
    }

    @Test
    void sizeIsCutDown_neverAboveThePosition() {
        assertThat(HyperliquidWire.size(new BigDecimal("-0.004319"), 5)).isEqualByComparingTo("0.00431");
        assertThat(HyperliquidWire.size(new BigDecimal("0.12859"), 4)).isEqualByComparingTo("0.1285");
    }

    @Test
    void nonPositivePriceIsRefused() {
        assertThatThrownBy(() -> HyperliquidWire.price(BigDecimal.ZERO, 4, RoundingMode.DOWN))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
