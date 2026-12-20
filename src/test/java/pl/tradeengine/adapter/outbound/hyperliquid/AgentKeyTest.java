package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Klucz agenta: brak to nie błąd (etap 0), zły format to błąd bez cytowania wartości, a sam klucz nie
 * pojawia się w żadnym tekście. Klucze tutaj są zmyślone — nigdy prawdziwe, także nie testnetowe.
 */
class AgentKeyTest {

    private static final String FAKE = "11".repeat(32);
    /** n − 1, największy poprawny klucz secp256k1. */
    private static final String MAX = "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364140";
    private static final String N = "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141";

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankMeansNoKey(String raw) {
        assertThat(AgentKey.fromConfig(raw)).isEmpty();
        assertThat(AgentKey.fromConfig(null)).isEmpty();
    }

    @Test
    void acceptsWithAndWithoutPrefix_anyCase_surroundingSpaces() {
        byte[] expected = HexFormat.of().parseHex(FAKE);
        assertThat(AgentKey.fromConfig(FAKE).orElseThrow().bytes()).isEqualTo(expected);
        assertThat(AgentKey.fromConfig("0x" + FAKE).orElseThrow().bytes()).isEqualTo(expected);
        assertThat(AgentKey.fromConfig("  0X" + FAKE + "\n").orElseThrow().bytes()).isEqualTo(expected);
        assertThat(AgentKey.fromConfig(MAX.toLowerCase()).orElseThrow().bytes())
                .isEqualTo(AgentKey.fromConfig(MAX).orElseThrow().bytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "11",                                                                   // za krótki
            "0x111111111111111111111111111111111111111111111111111111111111111",   // 63 znaki
            "0x11111111111111111111111111111111111111111111111111111111111111111", // 65 znaków
            "0xzz11111111111111111111111111111111111111111111111111111111111111",  // nie hex
            "0x1111111111111111111111111111111 11111111111111111111111111111111",  // spacja w środku
            "0x0000000000000000000000000000000000000000000000000000000000000000",  // zero
            "0x" + N                                                                // = n
    })
    void malformedIsRefused_withoutQuotingTheValue(String raw) {
        assertThatThrownBy(() -> AgentKey.fromConfig(raw))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PAIR_STOP_AGENT_KEY")
                .hasMessageNotContaining(raw.length() > 12 ? raw.substring(2, 12) : raw);
    }

    @Test
    void neverPrintsTheKey() {
        AgentKey key = AgentKey.fromConfig("0x" + FAKE).orElseThrow();
        assertThat(key.toString()).doesNotContain("1111").isEqualTo("AgentKey[ukryty]");
        assertThat("" + key).doesNotContain("1111");
    }

    @Test
    void bytesAreACopy() {
        AgentKey key = AgentKey.fromConfig(FAKE).orElseThrow();
        key.bytes()[0] = 0;
        assertThat(key.bytes()[0]).isEqualTo((byte) 0x11);
    }
}
