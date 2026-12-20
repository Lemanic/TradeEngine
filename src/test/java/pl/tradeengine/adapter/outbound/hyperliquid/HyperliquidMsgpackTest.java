package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Granice formatów msgpack wg specyfikacji (github.com/msgpack/msgpack/blob/master/spec.md) — wektory z SDK
 * ({@link HyperliquidSignerTest}) trafiają tylko w część z nich. Po obu stronach każdej granicy.
 */
class HyperliquidMsgpackTest {

    private static String hex(Object value) {
        return HexFormat.of().formatHex(HyperliquidMsgpack.pack(value));
    }

    @ParameterizedTest
    @CsvSource({
            "0, 00", "127, 7f",                                   // positive fixint
            "128, cc80", "255, ccff",                             // uint8
            "256, cd0100", "65535, cdffff",                       // uint16
            "65536, ce00010000", "4294967295, ceffffffff",        // uint32
            "4294967296, cf0000000100000000",                     // uint64 (oid zlecenia bywa > 2^32)
            "-1, ff", "-32, e0",                                  // negative fixint
            "-33, d0df", "-128, d080",                            // int8
            "-129, d1ff7f", "-32768, d18000",                     // int16
            "-32769, d2ffff7fff", "-2147483648, d280000000",      // int32
            "-2147483649, d3ffffffff7fffffff"                     // int64
    })
    void integers(long value, String expected) {
        assertThat(hex(value)).isEqualTo(expected);
        if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
            assertThat(hex((int) value)).as("Integer i Long dają te same bajty").isEqualTo(expected);
        }
    }

    @Test
    void strings() {
        assertThat(hex("")).isEqualTo("a0");
        assertThat(hex("a".repeat(31))).startsWith("bf").hasSize(2 + 62);
        assertThat(hex("a".repeat(32))).startsWith("d920").hasSize(4 + 64);        // str8, jak Python
        assertThat(hex("a".repeat(255))).startsWith("d9ff");
        assertThat(hex("a".repeat(256))).startsWith("da0100");
        assertThat(hex("a".repeat(65536))).startsWith("db00010000");
        assertThat(hex("ł")).as("długość w bajtach UTF-8, nie w znakach").isEqualTo("a2c582");
    }

    @Test
    void nilAndBooleans() {
        assertThat(hex(null)).isEqualTo("c0");
        assertThat(hex(true)).isEqualTo("c3");
        assertThat(hex(false)).isEqualTo("c2");
    }

    @Test
    void listsAndMaps_headersAtTheirBoundaries() {
        assertThat(hex(List.of())).isEqualTo("90");
        assertThat(hex(Collections.nCopies(15, 0))).startsWith("9f");
        assertThat(hex(Collections.nCopies(16, 0))).startsWith("dc0010");
        assertThat(hex(Collections.nCopies(65536, 0))).startsWith("dd00010000");
        assertThat(hex(map(15))).startsWith("8f");
        assertThat(hex(map(16))).startsWith("de0010");
    }

    @Test
    void mapKeepsInsertionOrder() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("b", 1);
        map.put("a", 2);
        assertThat(hex(map)).isEqualTo("82a16201a16102");
    }

    @Test
    void decimalsAreRefused_theyGoAsStrings() {
        assertThatThrownBy(() -> HyperliquidMsgpack.pack(1.5)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Map<String, Object> map(int size) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            map.put("k" + i, i);
        }
        return map;
    }
}
