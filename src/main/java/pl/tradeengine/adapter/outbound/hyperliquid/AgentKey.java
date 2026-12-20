package pl.tradeengine.adapter.outbound.hyperliquid;

import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Keys;

import java.math.BigInteger;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Klucz prywatny portfela API (agenta) Hyperliquid — może handlować, nie może wypłacać. Przychodzi tylko
 * spoza repo, ze zmiennej {@code PAIR_STOP_AGENT_KEY} (w prod zmienna użytkownika na Windowsie).
 *
 * <p>Wartość nie wychodzi z tej klasy w żadnym tekście: {@link #toString()} jej nie pokazuje, a komunikat
 * o złym formacie nie cytuje tego, co wpisano — błąd w kluczu ląduje w logu, a log nie jest sejfem.
 * Bajty dostaje tylko kod w tym pakiecie (podpisywanie zleceń, etap 1).
 */
public final class AgentKey {

    private static final Pattern HEX_64 = Pattern.compile("[0-9a-fA-F]{64}");

    /** Rząd krzywej secp256k1: klucz musi być w przedziale [1, n−1]. */
    private static final BigInteger SECP256K1_N =
            new BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16);

    private final byte[] bytes;

    private AgentKey(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * Pusty albo brak → brak klucza (etap 0 go nie potrzebuje). Przyjmuje 64 znaki hex z {@code 0x} albo bez,
     * wielkość liter i spacje dookoła bez znaczenia.
     *
     * @throws IllegalArgumentException gdy wartość jest, ale nie jest kluczem — bez cytowania jej
     */
    public static Optional<AgentKey> fromConfig(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String hex = raw.strip();
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        if (!HEX_64.matcher(hex).matches()) {
            throw new IllegalArgumentException(
                    "PAIR_STOP_AGENT_KEY ma zly format: oczekiwane 64 znaki hex (z 0x albo bez)");
        }
        BigInteger value = new BigInteger(hex, 16);
        if (value.signum() == 0 || value.compareTo(SECP256K1_N) >= 0) {
            throw new IllegalArgumentException("PAIR_STOP_AGENT_KEY nie jest poprawnym kluczem secp256k1");
        }
        return Optional.of(new AgentKey(HexFormat.of().parseHex(hex)));
    }

    /**
     * Adres portfela API wyliczony z klucza — publiczny, można go logować i porównać z tym, który giełda pokazuje
     * w More → API (i w {@code extraAgents} konta głównego). Małe litery, z {@code 0x}.
     */
    public String address() {
        return "0x" + Keys.getAddress(keyPair().getPublicKey());
    }

    ECKeyPair keyPair() {
        return ECKeyPair.create(bytes);
    }

    /** Kopia, żeby nikt nie podmienił klucza w miejscu. */
    byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public String toString() {
        return "AgentKey[ukryty]";
    }
}
