package pl.tradeengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private Signals signals = new Signals();

    /**
     * Skąd brać każdy typ sygnału ({@code SignalSources}). Domyślnie wszystko z TradingView;
     * {@code HL} wymaga {@code hyperliquid.enabled: true} — bez świec sygnały znikałyby po cichu,
     * więc taka konfiguracja wywraca start.
     */
    @Getter
    @Setter
    public static class Signals {

        private SignalSource divergences = SignalSource.TV;

        private SignalSource momentumPriceFvg = SignalSource.TV;

        /**
         * Strefy FVG na W1 przy {@code momentum-price-fvg: HL}. Z TradingView nigdy nie docierały
         * (skrypt podpisuje tygodniówkę jako {@code "W"}, którego aplikacja nie zna), więc domyślnie
         * wyłączone — przełączenie ma najpierw dać to samo co TV. Włączone: {@code
         * GRINDER_POSITION_W1_H4} dostaje strefy W1, jak go zaprojektowano.
         */
        private boolean w1Fvg = false;
    }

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

        private Shadow shadow = new Shadow();
    }

    /**
     * Etap 3: dywergencje Wavetrend DZ liczone ze świec, obok tych z TradingView. Zapis do
     * {@code shadow_divergence} jest zawsze, gdy {@code divergences} jest włączone; alerty na Telegram
     * z przedrostkiem {@code HL ·} — tylko przy {@code alerts: true}.
     */
    @Getter
    @Setter
    public static class Shadow {

        private boolean divergences = true;

        private boolean alerts = false;

        /**
         * Na których interwałach wysyłać alerty HL. Domyślnie bez M15 i M30: TradingView nie miał tam
         * w ostatnich 90 dniach ani jednego alertu dywergencji, więc nie byłoby z czym porównać,
         * a byłoby najwięcej wiadomości. Interwał musi też być w {@code app.strategies}.
         */
        private Set<Timeframe> alertTimeframes = EnumSet.of(Timeframe.H1, Timeframe.H2, Timeframe.H4,
                Timeframe.H8, Timeframe.H12, Timeframe.D1, Timeframe.D2, Timeframe.D3, Timeframe.W1);

        /** Świeca zamknięta dawniej niż to — bez alertu (uzupełnione po przerwie), ale zapisana. */
        private Duration maxAlertDelay = Duration.ofMinutes(15);

        /** Ile świec historii na interwał rozgrzewa wskaźniki przy starcie. */
        private int warmUpCandles = 300;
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
