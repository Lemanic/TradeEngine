package pl.tradeengine.adapter.inbound;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import pl.tradeengine.application.service.candle.CandleCollectionService;
import pl.tradeengine.application.service.candle.CandleStreamTracker;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleStream;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Napędza zbieranie świec. Wszystko dzieje się na <b>jednym wątku</b> ({@link Worker}):
 * rozgrzewka, aktualizacje ze strumienia, zamykanie zegarem, uzupełnianie dziur i czyszczenie.
 * Dzięki temu {@link CandleCollectionService} i {@link CandleStreamTracker} nie potrzebują
 * synchronizacji, a kolejność zdarzeń jest ta sama co w testach.
 *
 * <p>Kolejność przy starcie: rozgrzewka wszystkich rynków (pierwsze uruchomienie: kilkadziesiąt
 * minut, potem sekundy), dopiero potem strumień. To, co zamknęło się w trakcie, dociąga pierwszy
 * przegląd — rynek, z którego od dłuższego czasu nic nie przyszło, idzie przez
 * {@link CandleCollectionService#fillGap}, najwyżej raz na świecę M5.
 *
 * <p>Start nie blokuje aplikacji — {@link #start()} tylko zleca pracę wątkowi.
 */
public class CandleCollectionRunner implements SmartLifecycle, CandleStream.Listener {

    private static final Logger log = LoggerFactory.getLogger(CandleCollectionRunner.class);
    private static final Duration CATCH_UP_RETRY = Duration.ofMinutes(1);

    /** Jeden wątek roboczy — wydzielony, żeby testy wykonywały zadania od razu. */
    public interface Worker {
        void execute(Runnable task);

        void every(Runnable task, Duration initialDelay, Duration period);

        void shutdown();
    }

    public static Worker singleThread(String name) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
        return new Worker() {
            @Override
            public void execute(Runnable task) {
                executor.execute(task);
            }

            @Override
            public void every(Runnable task, Duration initialDelay, Duration period) {
                executor.scheduleWithFixedDelay(task, initialDelay.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void shutdown() {
                executor.shutdownNow();
            }
        };
    }

    private final CandleCollectionService service;
    private final CandleStreamTracker tracker;
    private final CandleStream stream;
    private final List<Market> markets;
    private final Map<Symbol, Market> bySymbol = new LinkedHashMap<>();
    private final Worker worker;
    private final Clock clock;
    private final Duration sweepInterval;
    private final Duration pruneInterval;
    private final Duration closeGrace;
    private final Consumer<Candle> liveUpdates;

    private final Set<Symbol> ready = new LinkedHashSet<>();
    private final Map<Symbol, Instant> gapAttempted = new HashMap<>();
    private volatile boolean running;
    private boolean connected;
    private Instant nextCatchUpRetry = Instant.MIN;

    public CandleCollectionRunner(CandleCollectionService service, CandleStreamTracker tracker, CandleStream stream,
                                  List<Market> markets, Worker worker, Clock clock, Duration sweepInterval,
                                  Duration pruneInterval, Duration closeGrace) {
        this(service, tracker, stream, markets, worker, clock, sweepInterval, pruneInterval, closeGrace, update -> {
        });
    }

    /**
     * @param liveUpdates dostaje każdą aktualizację trwającej świecy, na wątku roboczym, zanim
     *                    tracker zdecyduje o zamknięciu — tu wpinają się alerty cenowe, którym
     *                    zamknięta świeca przyszłaby za późno. Wyjątek z niego jest logowany i nie
     *                    zatrzymuje zbierania.
     */
    public CandleCollectionRunner(CandleCollectionService service, CandleStreamTracker tracker, CandleStream stream,
                                  List<Market> markets, Worker worker, Clock clock, Duration sweepInterval,
                                  Duration pruneInterval, Duration closeGrace, Consumer<Candle> liveUpdates) {
        this.service = service;
        this.tracker = tracker;
        this.stream = stream;
        this.markets = List.copyOf(markets);
        this.markets.forEach(market -> bySymbol.put(market.symbol(), market));
        this.worker = worker;
        this.clock = clock;
        this.sweepInterval = sweepInterval;
        this.pruneInterval = pruneInterval;
        this.closeGrace = closeGrace;
        this.liveUpdates = liveUpdates;
    }

    @Override
    public void start() {
        running = true;
        worker.execute(this::startUp);
    }

    @Override
    public void stop() {
        running = false;
        stream.close();
        worker.shutdown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void startUp() {
        if (markets.isEmpty()) {
            log.warn("Zbieranie swiec: brak rynkow w konfiguracji — strumien nie startuje");
            return;
        }
        Instant started = clock.instant();
        log.info("Zbieranie swiec: rozgrzewka {} rynkow", markets.size());
        catchUpPending();
        log.info("Zbieranie swiec: rozgrzewka gotowa w {}, gotowych rynkow {}/{}",
                Duration.between(started, clock.instant()), ready.size(), markets.size());
        stream.connect(markets, this);
        worker.every(this::sweep, sweepInterval, sweepInterval);
        worker.every(this::prune, Duration.ofMinutes(1), pruneInterval);
    }

    private void catchUpPending() {
        for (Market market : markets) {
            if (ready.contains(market.symbol())) {
                continue;
            }
            try {
                service.catchUp(market);
                ready.add(market.symbol());
            } catch (RuntimeException e) {
                log.error("Rozgrzewka {} nie udala sie, ponowie: {}", market.symbol().code(), e.toString());
            }
        }
        nextCatchUpRetry = clock.instant().plus(CATCH_UP_RETRY);
    }

    @Override
    public void onUpdate(Candle update) {
        submit(() -> {
            notifyLive(update);
            tracker.onUpdate(update).ifPresent(this::handleClosed);
        });
    }

    private void notifyLive(Candle update) {
        try {
            liveUpdates.accept(update);
        } catch (RuntimeException e) {
            log.error("Obsluga aktualizacji {} na zywo nie powiodla sie: {}", update.symbol().code(), e.toString(), e);
        }
    }

    @Override
    public void onConnected() {
        submit(() -> connected = true);
    }

    @Override
    public void onDisconnected() {
        submit(() -> {
            connected = false;
            tracker.clear();
        });
    }

    /**
     * Zleca zadanie z wątku strumienia. Po {@link #stop()} wiadomość, która była już w drodze,
     * trafiłaby do zamkniętego wątku roboczego — taka jest po prostu pomijana, bez błędu w logu
     * przy każdym restarcie.
     */
    private void submit(Runnable task) {
        if (!running) {
            return;
        }
        try {
            worker.execute(task);
        } catch (RejectedExecutionException e) {
            log.debug("Wiadomosc strumienia po zatrzymaniu pominieta");
        }
    }

    void sweep() {
        try {
            Instant now = clock.instant();
            if (ready.size() < markets.size() && !now.isBefore(nextCatchUpRetry)) {
                catchUpPending();
            }
            if (!connected) {
                return;
            }
            new ArrayList<>(tracker.closeDue(now)).forEach(this::handleClosed);
            for (Market market : markets) {
                if (ready.contains(market.symbol())) {
                    fillIfSilent(market, now);
                }
            }
        } catch (RuntimeException e) {
            log.error("Przeglad swiec nie udal sie: {}", e.toString(), e);
        }
    }

    /**
     * Rynek, którego następna M5 powinna już być zamknięta, a nie przyszła — bo nikt nim nie
     * handlował, bo strumień był zerwany, albo bo trwała rozgrzewka. Najwyżej jedna próba na
     * świecę M5, żeby milczący rynek nie zużywał budżetu co sekundę.
     */
    private void fillIfSilent(Market market, Instant now) {
        Instant last = service.lastM5(market).orElse(null);
        if (last == null) {
            return;
        }
        Instant nextClosedAt = last.plus(Timeframe.M5.getDuration().multipliedBy(2)).plus(closeGrace);
        if (now.isBefore(nextClosedAt)) {
            return;
        }
        Instant bucket = CandleBuckets.bucketStart(Timeframe.M5, now);
        if (bucket.equals(gapAttempted.get(market.symbol()))) {
            return;
        }
        gapAttempted.put(market.symbol(), bucket);
        try {
            service.fillGap(market);
        } catch (RuntimeException e) {
            log.warn("Uzupelnienie {} nie udalo sie: {}", market.symbol().code(), e.toString());
        }
    }

    private void handleClosed(Candle candle) {
        Market market = bySymbol.get(candle.symbol());
        if (market == null || !ready.contains(market.symbol())) {
            return;
        }
        try {
            service.onClosed(market, candle);
        } catch (RuntimeException e) {
            log.warn("Swieca {} {} nie przetworzona, nastepna sprobuje ponownie: {}",
                    candle.symbol().code(), candle.openTime(), e.toString());
        }
    }

    void prune() {
        try {
            int deleted = service.prune();
            if (deleted > 0) {
                log.info("Usunieto {} starych swiec", deleted);
            }
        } catch (RuntimeException e) {
            log.error("Czyszczenie swiec nie udalo sie: {}", e.toString(), e);
        }
    }
}
