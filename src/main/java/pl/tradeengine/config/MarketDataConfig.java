package pl.tradeengine.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pl.tradeengine.adapter.inbound.CandleCollectionRunner;
import pl.tradeengine.application.service.candle.LiveCandles;
import pl.tradeengine.adapter.outbound.file.JsonFileAccumulationLedgerStore;
import pl.tradeengine.adapter.outbound.file.JsonFileOverlayLedgerStore;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleSource;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleStream;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.adapter.outbound.hyperliquid.RequestWeightBudget;
import pl.tradeengine.application.service.candle.CandleCollectionService;
import pl.tradeengine.application.service.AlertDispatchService;
import pl.tradeengine.application.service.SignalSources;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService;
import pl.tradeengine.application.service.accumulation.DryRunInterval;
import pl.tradeengine.application.service.accumulation.OverlayDryRunService;
import pl.tradeengine.application.service.WebhookProcessingService;
import pl.tradeengine.application.service.candle.CandleSignalService;
import pl.tradeengine.application.service.candle.CompositeClosedCandleListener;
import pl.tradeengine.application.service.candle.LiveDivergences;
import pl.tradeengine.application.service.candle.CandleStreamTracker;
import pl.tradeengine.application.service.candle.ShadowDivergenceAlerts;
import pl.tradeengine.application.service.candle.ShadowDivergenceService;
import pl.tradeengine.application.service.candle.ShadowDivergenceSignals;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.application.service.pricealert.PriceAlertService;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.accumulation.AccumulationRule;
import pl.tradeengine.domain.accumulation.OverlayLedger;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;
import pl.tradeengine.domain.port.candle.CandleRepository;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;
import pl.tradeengine.domain.scenario.DoubleDivergenceScenario;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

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

    /**
     * Odbiorcy zamkniętych świec. Dywergencje (etap 3) liczą się zawsze, gdy włączone; z nich albo
     * alerty cienia {@code HL ·} obok TV ({@code signals.divergences: TV}), albo prawdziwe sygnały
     * ({@code HL}). Momentum, cena i FVG (etap 4) — tylko przy {@code signals.momentum-price-fvg: HL}.
     * Alerty cenowe — zawsze, jako ostatni odbiorca.
     *
     * <p>Druga instancja {@link DoubleDivergenceScenario} na dywergencjach z cienia <b>nie jest
     * beanem</b>: {@code ScenarioRegistry} zbiera wszystkie beany typu {@code Scenario} po
     * {@code name()}, a dwa o tej samej nazwie wywróciłyby start.
     */
    @Bean
    public ClosedCandleListener closedCandleListener(ShadowDivergenceRepository shadowDivergenceRepository,
                                                     AlertDispatchService alertDispatchService,
                                                     ScenarioRegistry scenarioRegistry,
                                                     WebhookProcessingService webhookProcessingService,
                                                     SignalSources signalSources,
                                                     MarketDataProperties allProperties,
                                                     PriceAlertService priceAlertService,
                                                     AccumulationDryRunProperties accumulationDryRun,
                                                     AccumulationDryRunH8Properties accumulationDryRunH8,
                                                     AccumulationOverlayDryRunProperties accumulationOverlay,
                                                     AccumulationTradeRepository accumulationTrades,
                                                     NotificationPublisher notificationPublisher) {
        MarketDataProperties.Shadow shadow = properties.getShadow();
        List<ClosedCandleListener> listeners = new ArrayList<>();

        boolean liveDivergences = signalSources.divergences() == SignalSource.HL;
        if (shadow.isDivergences() || liveDivergences) {
            ShadowDivergenceService.DivergenceHandler handler = null;
            if (liveDivergences) {
                handler = new LiveDivergences(webhookProcessingService, shadow.getMaxAlertDelay(), clock);
                log.info("Dywergencje ze swiec jako prawdziwe sygnaly (HL); webhook /divergence ignorowany");
            } else if (shadow.isAlerts()) {
                DoubleDivergenceScenario strategy =
                        new DoubleDivergenceScenario(new ShadowDivergenceSignals(shadowDivergenceRepository));
                handler = new ShadowDivergenceAlerts(strategy, alertDispatchService,
                        tf -> scenarioRegistry.getScenariosFor(tf).stream().anyMatch(s -> strategy.name().equals(s.name())),
                        shadow.getAlertTimeframes(), shadow.getMaxAlertDelay(), clock);
                log.info("Alerty HL (cien) wlaczone na {}", shadow.getAlertTimeframes());
            }
            listeners.add(new ShadowDivergenceService(shadowDivergenceRepository, handler, clock));
        }
        if (signalSources.momentumPriceFvg() == SignalSource.HL) {
            boolean w1Fvg = allProperties.getSignals().isW1Fvg();
            listeners.add(new CandleSignalService(webhookProcessingService, w1Fvg));
            log.info("Momentum, cena i FVG ze swiec (HL), FVG W1 {}; webhooki /momentum /price /fvg ignorowane",
                    w1Fvg ? "wlaczone" : "wylaczone");
        }
        for (AbstractAccumulationDryRunProperties dryRun : List.of(accumulationDryRun, accumulationDryRunH8)) {
            if (dryRun.isEnabled()) {
                listeners.add(accumulationDryRun(dryRun, accumulationTrades, notificationPublisher));
            }
        }
        if (accumulationOverlay.isEnabled()) {
            listeners.add(overlayDryRun(accumulationOverlay, accumulationTrades, notificationPublisher));
        }
        checkStateFiles(accumulationDryRun, accumulationDryRunH8, accumulationOverlay);
        if (listeners.isEmpty()) {
            log.info("Zadnych sygnalow ze swiec — tylko zbieranie i alerty cenowe");
        }
        // Alerty cenowe zawsze: zamknięte M5 (także dociągnięte po przerwie) to ich druga droga obok
        // aktualizacji na żywo — patrz candleCollectionRunner.
        listeners.add(priceAlertService.closedCandles());
        return listeners.size() == 1 ? listeners.get(0) : new CompositeClosedCandleListener(listeners);
    }

    /**
     * Akumulacja na sucho — nie bean: drugi bean typu {@link ClosedCandleListener} rozjechałby wstrzykiwanie do
     * {@link CandleCollectionService}. Symbol musi być zbieranym rynkiem, inaczej nic by nie przyszło po cichu.
     */
    AccumulationDryRunService accumulationDryRun(AbstractAccumulationDryRunProperties p, AccumulationTradeRepository trades,
                                                 NotificationPublisher publisher) {
        boolean collected = markets(properties.getMarkets()).stream().anyMatch(m -> m.symbol().code().equals(p.getSymbol()));
        if (!collected) {
            throw new IllegalStateException("accumulation.dry-run.symbol=" + p.getSymbol()
                    + " nie jest zbieranym rynkiem (market-data.hyperliquid.markets)");
        }
        AccumulationDryRunService.Settings settings = new AccumulationDryRunService.Settings(new Symbol(p.getSymbol()),
                side(p.getBuy()), side(p.getSell()),
                new AccumulationLedger.Settings(p.getStartCapital(), p.getFloorPrice(), p.getTargetPrice(),
                        p.getLossAtFloor(), p.getMaxLeverage(), p.getBasePositionShare(), p.getStepPct(), p.getFundingApr(), p.getFundingReserveDays(), p.getMaintenanceMargin(),
                        p.getMinOrderUsd(), p.getTopUps().stream()
                        .map(t -> new AccumulationLedger.TopUp(t.getPrice(), t.getUsd())).toList(), p.getSellMode()),
                p.getMaxSignalDelay(), p.getLiquidationWarningPct(), p.getVariant());
        // the prefix (or silence) for this run only; the publisher itself never throws
        NotificationPublisher own = !p.isNotify() ? text -> { } : text -> publisher.send(p.getMessagePrefix() + text);
        log.info("Akumulacja na sucho {} wlaczona: {} · kupno {}>{}>{} −{}/−{} · sprzedaz {}>{}>{} +{}/+{} · stan w {} · Telegram {}",
                p.getVariant(), p.getSymbol(), p.getBuy().getContext(), p.getBuy().getWindow(), p.getBuy().getEntry(),
                p.getBuy().getContextLevel(), p.getBuy().getWindowLevel(), p.getSell().getContext(), p.getSell().getWindow(),
                p.getSell().getEntry(), p.getSell().getContextLevel(), p.getSell().getWindowLevel(), p.getStateFile(),
                p.isNotify() ? "tak" : "nie");
        return new AccumulationDryRunService(settings, new JsonFileAccumulationLedgerStore(Path.of(p.getStateFile())),
                trades, own, clock);
    }

    /** Two enabled dry runs on one state file would overwrite each other's account: stop the start instead. */
    static void checkStateFiles(AbstractAccumulationDryRunProperties first, AbstractAccumulationDryRunProperties second,
                                AccumulationOverlayDryRunProperties overlay) {
        Set<String> files = new HashSet<>();
        List<String> enabled = new ArrayList<>();
        if (first.isEnabled()) {
            enabled.add(first.getStateFile());
        }
        if (second.isEnabled()) {
            enabled.add(second.getStateFile());
        }
        if (overlay.isEnabled()) {
            enabled.add(overlay.getStateFile());
        }
        for (String file : enabled) {
            if (!files.add(Path.of(file).toAbsolutePath().normalize().toString())) {
                throw new IllegalStateException("dwie wersje na sucho nie mogą mieć wspólnego pliku stanu: " + file);
            }
        }
    }

    /** HODL plus an overlay on dry run — not a bean, for the same reason as {@link #accumulationDryRun}. */
    OverlayDryRunService overlayDryRun(AccumulationOverlayDryRunProperties p, AccumulationTradeRepository trades,
                                       NotificationPublisher publisher) {
        boolean collected = markets(properties.getMarkets()).stream().anyMatch(m -> m.symbol().code().equals(p.getSymbol()));
        if (!collected) {
            throw new IllegalStateException("accumulation.overlay-tao.symbol=" + p.getSymbol()
                    + " nie jest zbieranym rynkiem (market-data.hyperliquid.markets)");
        }
        if (p.getVariant() == null || p.getVariant().isBlank() || p.getVariant().length() > 16) {
            throw new IllegalStateException("accumulation.overlay-tao.variant musi mieć 1–16 znaków: " + p.getVariant());
        }
        OverlayDryRunService.Settings settings = new OverlayDryRunService.Settings(new Symbol(p.getSymbol()),
                side(p.getBuy()), side(p.getSell()),
                new OverlayLedger.Settings(p.getStartCapital(), p.getMaxLeverage(), p.getPacketShare(), p.getTakeProfitPct(),
                        p.getFundingApr(), p.getMaintenanceMargin(), p.getMinOrderUsd()),
                p.getMaxSignalDelay(), p.getLiquidationWarningPct(), p.getVariant());
        NotificationPublisher own = !p.isNotify() ? text -> { } : text -> publisher.send(p.getMessagePrefix() + text);
        log.info("Nakladka na sucho {} wlaczona: {} · rdzen {} USD · do {}x, paczka {} · TP +{}% · kupno {}>{}>{} −{}/−{} · sprzedaz {}>{}>{} +{}/+{} · stan w {} · Telegram {}",
                p.getVariant(), p.getSymbol(), p.getStartCapital(), p.getMaxLeverage(), p.getPacketShare(), p.getTakeProfitPct(),
                p.getBuy().getContext(), p.getBuy().getWindow(), p.getBuy().getEntry(), p.getBuy().getContextLevel(),
                p.getBuy().getWindowLevel(), p.getSell().getContext(), p.getSell().getWindow(), p.getSell().getEntry(),
                p.getSell().getContextLevel(), p.getSell().getWindowLevel(), p.getStateFile(), p.isNotify() ? "tak" : "nie");
        return new OverlayDryRunService(settings, new JsonFileOverlayLedgerStore(Path.of(p.getStateFile())), trades, own, clock);
    }

    /** Levels are distances from zero; in the rule both sides wait below −level (selling on mirrored data). */
    private static AccumulationDryRunService.Side side(AbstractAccumulationDryRunProperties.Layers l) {
        return new AccumulationDryRunService.Side(DryRunInterval.parse(l.getContext()), DryRunInterval.parse(l.getWindow()),
                DryRunInterval.parse(l.getEntry()),
                new AccumulationRule.Config(-l.getContextLevel(), -l.getWindowLevel(), l.getMinStepPct(), l.getContextBarsAfterTurn()));
    }

    @Bean
    public CandleCollectionService candleCollectionService(CandleRepository candleRepository,
                                                           HyperliquidCandleSource hyperliquidCandleSource,
                                                           ClosedCandleListener closedCandleListener) {
        return new CandleCollectionService(candleRepository, hyperliquidCandleSource, clock,
                properties.getHistoryCandles(), properties.getRetention(), closedCandleListener,
                properties.getShadow().getWarmUpCandles());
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
                                                         List<Market> candleMarkets,
                                                         PriceAlertService priceAlertService,
                                                         ObjectProvider<PairStopService> pairStopService,
                                                         LiveCandles liveCandles) {
        PairStopService pairStop = pairStopService.getIfAvailable();
        Consumer<Candle> liveUpdates = update -> {
            // Cena dla API rynku najpierw: to tylko zapis do mapy, a dalej nie może jej zatrzymać
            // żaden błąd. Alerty cenowe i SL na parze osobno, żeby błąd jednego nie zatrzymał drugiego.
            liveCandles.onLiveUpdate(update);
            if (pairStop == null) {
                priceAlertService.onLiveUpdate(update);
                return;
            }
            try {
                priceAlertService.onLiveUpdate(update);
            } finally {
                pairStop.onLiveUpdate(update);
            }
        };
        return new CandleCollectionRunner(candleCollectionService, new CandleStreamTracker(properties.getCloseGrace()),
                hyperliquidCandleStream, candleMarkets, CandleCollectionRunner.singleThread("candle-collector"),
                clock, properties.getSweepInterval(), properties.getPruneInterval(), properties.getCloseGrace(),
                liveUpdates);
    }
}
