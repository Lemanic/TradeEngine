package pl.tradeengine.adapter.outbound.hyperliquid;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Podpis co do bajta z oficjalnym SDK w Pythonie ({@code hyperliquid/signing-vectors.json}, generator obok:
 * {@code signing_vectors.py}, klucz zmyślony). Trzy piętra osobno — msgpack, hash, podpis — żeby przy
 * rozjeździe było widać, które się rozjechało. Przypadki: zlecenie na testnecie, zamknięcie pary dwoma
 * zleceniami IOC reduce-only z cloid na mainnecie, to samo na subkoncie ({@code vaultAddress}), anulowanie z
 * dużym i małym oid.
 */
class HyperliquidSignerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode VECTORS = load();

    private static JsonNode load() {
        try (InputStream in = HyperliquidSignerTest.class.getResourceAsStream("/hyperliquid/signing-vectors.json")) {
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<JsonNode> cases() {
        return StreamSupport.stream(VECTORS.get("cases").spliterator(), false).toList();
    }

    /** Jackson czyta mapę jako LinkedHashMap — kolejność kluczy jak w SDK — a małe liczby jako Integer, duże jako Long. */
    static Map<String, Object> action(JsonNode vector) {
        return JSON.convertValue(vector.get("action"), new TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    private static String vault(JsonNode vector) {
        return vector.get("vault").isNull() ? null : vector.get("vault").asText();
    }

    private final AgentKey key = AgentKey.fromConfig(VECTORS.get("key").asText()).orElseThrow();

    @ParameterizedTest(name = "{index}")
    @MethodSource("cases")
    void msgpackBytesMatchTheSdk(JsonNode vector) {
        assertThat(HexFormat.of().formatHex(HyperliquidMsgpack.pack(action(vector))))
                .as(vector.get("name").asText())
                .isEqualTo(vector.get("msgpack").asText());
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("cases")
    void actionHashMatchesTheSdk(JsonNode vector) {
        byte[] hash = HyperliquidSigner.actionHash(action(vector), vector.get("nonce").asLong(), vault(vector));
        assertThat(HexFormat.of().formatHex(hash)).as(vector.get("name").asText()).isEqualTo(vector.get("hash").asText());
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("cases")
    void signatureMatchesTheSdk(JsonNode vector) {
        HyperliquidSigner signer = new HyperliquidSigner(key, vector.get("mainnet").asBoolean());
        HyperliquidSigner.Signature signature = signer.sign(action(vector), vector.get("nonce").asLong(), vault(vector));
        JsonNode expected = vector.get("sig");
        assertThat(signature).as(vector.get("name").asText()).isEqualTo(new HyperliquidSigner.Signature(
                expected.get("r").asText(), expected.get("s").asText(), expected.get("v").asInt()));
    }

    @Test
    void addressDerivedFromTheKeyMatchesTheSdk() {
        assertThat(key.address()).isEqualToIgnoringCase(VECTORS.get("address").asText());
        assertThat(key.address()).startsWith("0x").isLowerCase();
    }

    /** Testnet i mainnet to inne podpisy tej samej akcji — zlecenie z testnetu nie przejdzie na prawdziwym koncie. */
    @Test
    void mainnetAndTestnetSignaturesDiffer() {
        JsonNode vector = cases().getFirst();
        var testnet = new HyperliquidSigner(key, false).sign(action(vector), 1, null);
        var mainnet = new HyperliquidSigner(key, true).sign(action(vector), 1, null);
        assertThat(testnet).isNotEqualTo(mainnet);
    }

    /** Subkonto wchodzi do hasha — podpis za konto główne nie zadziała na subkoncie i odwrotnie. */
    @Test
    void theSubaccountIsPartOfTheHash() {
        JsonNode vector = cases().getFirst();
        assertThat(HyperliquidSigner.actionHash(action(vector), 1, null))
                .isNotEqualTo(HyperliquidSigner.actionHash(action(vector), 1, "0x" + "ab".repeat(20)));
    }
}
