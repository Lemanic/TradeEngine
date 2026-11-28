package pl.tradeengine.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.tradeengine.adapter.inbound.CandleCollectionRunner;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleSource;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleStream;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.adapter.outbound.hyperliquid.RequestWeightBudget;
import pl.tradeengine.application.service.candle.CandleCollectionService;
import pl.tradeengine.application.service.candle.CandleStreamTracker;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleRepository;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Zbieranie świec z Hyperliquid. Całość istnieje tylko przy
 * {@code market-data.hyperliquid.enabled: true} — w testach i w dev flaga jest wyłączona.
 *
 * <p>Uwaga przy wdrożeniu: tabela {@code market_candle} musi istnieć <b>niezależnie</b> od flagi,
 * bo encję widzi {@code ddl-auto: validate} na prodzie zawsze ({@code sql/market_candle_schema.sql}).
 *
 * <p>{@link HyperliquidClient} jest wspólny z portfelem — ten sam host i te same timeouty; adres
 * bazowy idzie z tej konfiguracji przy każdym zapytaniu.
 */
@Configuration
@ConditionalOnProperty(prefix = "market-data.hyperliquid", name = "enabled", havingValue = "true")
public class MarketDataConfig {

    private static final Logger log = LoggerFactory.getLogger(MarketDataConfig.class);

    private final MarketDataProperties.Hyperliquid properties;
    private final Clock clock = Clock.systemUTC();

    public MarketDataConfig(MarketDataProperties properties) {
        this.properties = properties.getHyperliquid();
    }

    /** Rynki z YAML-a, sprawdzone przy starcie: pusty albo zdublowany wpis wywraca start. */
    @Bean
    public List<Market> candleMarkets() {
        List<Market> markets = markets(properties.getMarkets());
        if (markets.isEmpty()) {
            log.warn("Zbieranie swiec wlaczone, ale market-data.hyperliquid.markets jest puste");
        }
        return markets;
    }

    static List<Market> markets(List<MarketDataProperties.MarketEntry> entries) {
        Set<String> coins = new HashSet<>();
        Set<String> symbols = new HashSet<>();
        return entries.stream().map(entry -> {
            if (entry.getCoin() == null || entry.getSymbol() == null) {
                throw new IllegalStateException("Wpis rynku bez coin albo symbol: coin=" + entry.getCoin()
                        + ", symbol=" + entry.getSymbol());
            }
            if (!coins.add(entry.getCoin())) {
                throw new IllegalStateException("Rynek " + entry.getCoin() + " wpisany dwa razy");
            }
            if (!symbols.add(entry.getSymbol())) {
                throw new IllegalStateException("Symbol " + entry.getSymbol() + " przypisany dwom rynkom");
            }
            return new Market(entry.getCoin(), new Symbol(entry.getSymbol()), entry.getPriceMultiplier());
        }).toList();
    }

    @Bean
    public HyperliquidCandleSource hyperliquidCandleSource(HyperliquidClient hyperliquidClient) {
        return new HyperliquidCandleSource(hyperliquidClient, properties.getBaseUrl(),
                RequestWeightBudget.perMinute(properties.getRequestWeightPerMinute()), clock);
    }

    @Bean
    public CandleCollectionService candleCollectionService(CandleRepository candleRepository,
                                                           HyperliquidCandleSource hyperliquidCandleSource) {
        return new CandleCollectionService(candleRepository, hyperliquidCandleSource, clock,
                properties.getHistoryCandles(), properties.getRetention());
    }

    /**
     * Celowo <b>nie</b> bean: przy {@code @EnableScheduling} Spring bierze jedyny bean typu
     * {@link ScheduledExecutorService} jako wykonawcę wszystkich {@code @Scheduled} — snapshoty
     * portfela i alerty o filach chodziłyby wtedy na wątku strumienia świec.
     */
    private final ScheduledExecutorService streamExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "candle-stream");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdownStreamExecutor() {
        streamExecutor.shutdownNow();
    }

    @Bean
    public HyperliquidCandleStream hyperliquidCandleStream() {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return new HyperliquidCandleStream(properties.getWsUrl(), HyperliquidCandleStream.connector(httpClient),
                HyperliquidCandleStream.scheduler(streamExecutor), clock,
                properties.getPingInterval(), properties.getMaxReconnectDelay());
    }

    @Bean
    public CandleCollectionRunner candleCollectionRunner(CandleCollectionService candleCollectionService,
                                                         HyperliquidCandleStream hyperliquidCandleStream,
                                                         List<Market> candleMarkets) {
        return new CandleCollectionRunner(candleCollectionService, new CandleStreamTracker(properties.getCloseGrace()),
                hyperliquidCandleStream, candleMarkets, CandleCollectionRunner.singleThread("candle-collector"),
                clock, properties.getSweepInterval(), properties.getPruneInterval(), properties.getCloseGrace());
    }
}
