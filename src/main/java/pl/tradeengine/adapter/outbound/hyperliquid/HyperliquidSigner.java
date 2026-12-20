package pl.tradeengine.adapter.outbound.hyperliquid;

import org.web3j.crypto.Hash;
import org.web3j.crypto.Sign;
import org.web3j.utils.Numeric;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Podpis „akcji L1” Hyperliquid (zlecenie, anulowanie) kluczem agenta — przepisany z {@code sign_l1_action}
 * oficjalnego SDK w Pythonie:
 *
 * <ol>
 *   <li>{@code hash = keccak(msgpack(akcja) ‖ nonce (8 B, big endian) ‖ 0x00 | 0x01 ‖ adres subkonta)};</li>
 *   <li>„phantom agent” {@code {source: "a" (mainnet) | "b" (testnet), connectionId: hash}};</li>
 *   <li>podpis EIP-712 tego agenta w domenie {@code Exchange / 1 / chainId 1337 / adres zerowy}.</li>
 * </ol>
 *
 * <p>Pomyłka w którymkolwiek bajcie nie daje błędu podpisu, tylko <em>inny poprawny podpis</em> — giełda odzyskuje
 * z niego inny adres i odpowiada, że takiego konta nie zna. Dlatego {@code HyperliquidSignerTest} porównuje
 * bajty msgpack, hash i podpis z wektorami wygenerowanymi przez SDK.
 */
public final class HyperliquidSigner {

    private static final byte[] DOMAIN_TYPE_HASH = keccak(
            "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)");
    private static final byte[] AGENT_TYPE_HASH = keccak("Agent(string source,bytes32 connectionId)");
    private static final byte[] DOMAIN_SEPARATOR = keccak(concat(
            DOMAIN_TYPE_HASH,
            keccak("Exchange"),
            keccak("1"),
            uint256(BigInteger.valueOf(1337)),
            new byte[32]));                           // verifyingContract = 0x000…0, dopełniony do 32 B

    /** Podpis w kształcie, którego oczekuje {@code /exchange}: r i s jako hex bez zer z przodu, v = 27 | 28. */
    public record Signature(String r, String s, int v) {
    }

    private final AgentKey key;
    private final boolean mainnet;

    public HyperliquidSigner(AgentKey key, boolean mainnet) {
        this.key = key;
        this.mainnet = mainnet;
    }

    public boolean mainnet() {
        return mainnet;
    }

    /** @param vaultAddress adres subkonta, za które składamy zlecenie, albo {@code null} dla konta głównego */
    public Signature sign(Map<String, Object> action, long nonce, String vaultAddress) {
        byte[] connectionId = actionHash(action, nonce, vaultAddress);
        byte[] structHash = keccak(concat(AGENT_TYPE_HASH, keccak(mainnet ? "a" : "b"), connectionId));
        byte[] digest = keccak(concat(new byte[]{0x19, 0x01}, DOMAIN_SEPARATOR, structHash));
        Sign.SignatureData signature = Sign.signMessage(digest, key.keyPair(), false);
        return new Signature(
                Numeric.toHexStringWithPrefix(new BigInteger(1, signature.getR())),
                Numeric.toHexStringWithPrefix(new BigInteger(1, signature.getS())),
                signature.getV()[0]);
    }

    static byte[] actionHash(Map<String, Object> action, long nonce, String vaultAddress) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.writeBytes(HyperliquidMsgpack.pack(action));
        data.writeBytes(ByteBuffer.allocate(Long.BYTES).putLong(nonce).array());
        if (vaultAddress == null) {
            data.write(0x00);
        } else {
            data.write(0x01);
            data.writeBytes(Numeric.hexStringToByteArray(vaultAddress));
        }
        return Hash.sha3(data.toByteArray());
    }

    private static byte[] keccak(String text) {
        return Hash.sha3(text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] keccak(byte[] bytes) {
        return Hash.sha3(bytes);
    }

    private static byte[] uint256(BigInteger value) {
        return Numeric.toBytesPadded(value, 32);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
