package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * SL na parze long + short na subkoncie Hyperliquid, etap 0 — tylko alert ({@code docs/pair-stop-loss-plan.md}).
 * Potrzebuje {@code market-data.hyperliquid.enabled: true} (ceny ze strumienia świec) i adresu subkonta.
 *
 * <p>Adres tylko spoza repo (repo jest publiczne): {@code PAIR_STOP_ADDRESS}. Bez niego funkcja działa,
 * ale komenda odpowiada, że nie może odczytać pozycji — brak zmiennej nie wywraca startu.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "pair-stop")
public class PairStopProperties {

    private boolean enabled = false;

    /** Adres subkonta, na którym gram parę. */
    private String address = "";

    private String baseUrl = "https://api.hyperliquid.xyz";

    /**
     * Klucz prywatny portfela API (agenta) — tylko ze zmiennej {@code PAIR_STOP_AGENT_KEY}, nigdy w YAML-u w repo.
     * Etap 0 go nie używa: start tylko sprawdza format i zapisuje w logu „ustawiony” albo błąd, bez wartości.
     * Bez Lombokowego {@code toString} w tej klasie, żeby nikt nie wypisał go razem z resztą ustawień.
     */
    private String agentKey = "";

    /** Co ile odczytywać pozycje subkonta (waga 2 z 1200/min). */
    private Duration refreshInterval = Duration.ofSeconds(30);

    /** Cena starsza niż to nie liczy wyniku — stop nie jest wtedy sprawdzany, a po chwili przychodzi ostrzeżenie. */
    private Duration maxPriceAge = Duration.ofSeconds(60);

    /** Po tylu nieudanych odczytach pozycji z rzędu — ostrzeżenie, że stop liczy na starych nogach. */
    private Duration blindAfter = Duration.ofMinutes(5);
}
