package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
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

    /**
     * Etap 1: po wyzwoleniu aplikacja sama zamyka obie nogi (IOC reduce-only). Wymaga {@code agent-key} — bez niego
     * albo ze złym start się przerywa, bo stop, który ma zamknąć parę i nie może, nie może wyglądać na włączony.
     */
    private boolean autoClose = false;

    /** Granica ceny zamknięcia od środka księgi: 0.01 = 1%. Szerzej — pewniejsze wykonanie, gorsza cena. */
    private BigDecimal closeSlippage = new BigDecimal("0.01");

    /**
     * Czy {@code address} to subkonto konta, które zatwierdziło agenta (wtedy zlecenia idą z {@code vaultAddress}).
     * {@code false} tylko gdy para stoi na samym koncie agenta — tak testujemy na testnecie, gdzie subkonta nie ma.
     */
    private boolean subaccount = true;

    /**
     * Co ile odczytywać pozycje subkonta (waga 2 z 1200/min, czyli 24/min przy 5 s). Między odczytami stop liczy na
     * poprzednich wielkościach nóg — test na testnecie 2026-12-19: dołożony short BTC za 5 900 $ wszedł z od razu
     * −7 $ (płytka księga), a stop przy 30 s mógł go nie widzieć przez pół minuty. Stąd 5 s.
     */
    private Duration refreshInterval = Duration.ofSeconds(5);

    /** Cena starsza niż to nie liczy wyniku — stop nie jest wtedy sprawdzany, a po chwili przychodzi ostrzeżenie. */
    private Duration maxPriceAge = Duration.ofSeconds(60);

    /** Po tylu nieudanych odczytach pozycji z rzędu — ostrzeżenie, że stop liczy na starych nogach. */
    private Duration blindAfter = Duration.ofMinutes(5);
}
