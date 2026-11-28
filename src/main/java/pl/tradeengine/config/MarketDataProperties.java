package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Zbieranie świec z Hyperliquid — etap 2 migracji z TradingView
 * ({@code docs/tradingview-to-hyperliquid.md}). Na tym etapie tylko zbiera do bazy, żadnych
 * zdarzeń.
 *
 * <p>Interwały nie są konfigurowalne: M5 to baza, z niej M15…D1, z D1 — D2, D3 i W1
 * ({@code CandleCollectionService}). Konfiguruje się rynki i budżet.
 */
@ConfigurationProperties(prefix = "market-data")
@Getter
@Setter
public class MarketDataProperties {

    private Hyperliquid hyperliquid = new Hyperliquid();

    @Getter
    @Setter
    public static class Hyperliquid {

        private boolean enabled = false;

        private String baseUrl = "https://api.hyperliquid.xyz";

        private URI wsUrl = URI.create("wss://api.hyperliquid.xyz/ws");

        /**
         * Ile z limitu 1200/min na IP mogą zużyć świece. Reszta zostaje dla alertów o filach
         * (~27/min) i portfela. Waży tylko rozgrzewka i uzupełnianie dziur — strumień nic.
         */
        private int requestWeightPerMinute = 900;

        /** Ile świec historii na interwał pobrać przy pierwszym starcie; Hyperliquid daje najwyżej 5000. */
        private int historyCandles = 5000;

        /** Tyle po końcu świecy jej ostatni stan ze strumienia uznajemy za ostateczny. */
        private Duration closeGrace = Duration.ofSeconds(5);

        /** Jak często zegar sprawdza świece do zamknięcia i rynki, z których nic nie przyszło. */
        private Duration sweepInterval = Duration.ofSeconds(1);

        private Duration pingInterval = Duration.ofSeconds(50);

        private Duration maxReconnectDelay = Duration.ofSeconds(60);

        private Duration pruneInterval = Duration.ofHours(6);

        /** Interwał bez wpisu trzymany jest bez limitu. */
        private Map<Timeframe, Duration> retention = new EnumMap<>(Map.of(
                Timeframe.M5, Duration.ofDays(30),
                Timeframe.M15, Duration.ofDays(365),
                Timeframe.M30, Duration.ofDays(365)));

        private List<MarketEntry> markets = new ArrayList<>();
    }

    @Getter
    @Setter
    public static class MarketEntry {

        /** Nazwa u Hyperliquid: {@code BTC}, {@code kPEPE}, {@code xyz:XYZ100}. */
        private String coin;

        /** Nazwa w aplikacji — ta, pod którą sygnały przychodzą dziś z TradingView. */
        private String symbol;

        /** {@code 0.001} dla rynków {@code k*}, wycenianych za 1000 sztuk. */
        private BigDecimal priceMultiplier = BigDecimal.ONE;
    }
}
