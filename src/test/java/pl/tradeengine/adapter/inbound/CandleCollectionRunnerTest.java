package pl.tradeengine.adapter.inbound;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.application.service.candle.CandleCollectionService;
import pl.tradeengine.application.service.candle.CandleStreamTracker;
import pl.tradeengine.application.service.candle.FakeCandleExchange;
import pl.tradeengine.application.service.candle.InMemoryCandleRepository;
import pl.tradeengine.application.service.candle.MutableClock;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleSource;
import pl.tradeengine.domain.port.candle.CandleStream;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Kolejnosc i odpornosc: rozgrzewka przed strumieniem, zamykanie zegarem, zerwanie strumienia,
 * milczacy rynek, powtorka nieudanej rozgrzewki. Usluga jest prawdziwa, gielda i strumien sa atrapami,
 * a "watek roboczy" wykonuje zadania od razu.
 */
class CandleCollectionRunnerTest {

    private static final Market BTC = new Market("BTC", new Symbol("BTCUSDT"), BigDecimal.ONE);
    private static final Market ETH = new Market("ETH", new Symbol("ETHUSDT"), BigDecimal.ONE);
    private static final Instant LISTED = Instant.parse("2026-11-20T00:00:00Z");
    private static final Instant START = Instant.parse("2026-11-28T13:47:00Z");
    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final Duration M5 = Duration.ofMinutes(5);

    /** Wykonuje zadania od razu; okresowe odklada do recznego uruchomienia. */
    private static final class ImmediateWorker implements CandleCollectionRunner.Worker {
        final List<Map.Entry<Runnable, Duration>> periodic = new ArrayList<>();
        boolean shutDown;

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public void every(Runnable task, Duration initialDelay, Duration period) {
            periodic.add(Map.entry(task, period));
        }

        @Override
        public void shutdown() {
            shutDown = true;
        }
    }

    private final class FakeStream implements CandleStream {
        List<Market> markets;
        Listener listener;
        boolean closed;
        int btcM5AtConnect;

        @Override
        public void connect(List<Market> markets, Listener listener) {
            this.markets = markets;
            this.listener = listener;
            this.btcM5AtConnect = repository.all(BTC.symbol(), Timeframe.M5).size();
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** Dwie gieldy-atrapy pod jednym zrodlem, po coin. */
    private record RoutingSource(Map<String, FakeCandleExchange> byCoin) implements CandleSource {
        @Override
        public Set<Timeframe> nativeTimeframes() {
            return byCoin.values().iterator().next().nativeTimeframes();
        }

        @Override
        public List<Candle> fetchClosed(Market market, Timeframe timeframe, Instant from) {
            return byCoin.get(market.coin()).fetchClosed(market, timeframe, from);
        }
    }

    private MutableClock clock;
    private InMemoryCandleRepository repository;
    private FakeCandleExchange btc;
    private FakeCandleExchange eth;
    private CandleCollectionService service;
    private ImmediateWorker worker;
    private FakeStream stream;
    private CandleCollectionRunner runner;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(START);
        repository = new InMemoryCandleRepository();
        btc = new FakeCandleExchange(BTC, clock, LISTED, 5000);
        eth = new FakeCandleExchange(ETH, clock, LISTED, 5000);
        btc.tradeUntilNow();
        eth.tradeUntilNow();
        service = new CandleCollectionService(repository, new RoutingSource(Map.of("BTC", btc, "ETH", eth)), clock,
                5000, Map.of(Timeframe.M5, Duration.ofDays(30)));
        worker = new ImmediateWorker();
        stream = new FakeStream();
        runner = runner(List.of(BTC, ETH));
    }

    private CandleCollectionRunner runner(List<Market> markets) {
        return new CandleCollectionRunner(service, new CandleStreamTracker(GRACE), stream, markets, worker, clock,
                Duration.ofSeconds(1), Duration.ofHours(6), GRACE);
    }

    private void tradeUntilNow() {
        btc.tradeUntilNow();
        eth.tradeUntilNow();
    }

    private void sweep() {
        worker.periodic.get(0).getKey().run();
    }

    /**
     * Aktualizacja ze strumienia: pelny stan swiecy BTC otwartej w {@code open}, wyslana teraz,
     * czyli zanim swieca sie zamknela. Atrapa gieldy zna tylko zamkniete swiece, wiec jej koncowy
     * stan bierzemy "z przyszlosci" i cofamy zegar.
     */
    private Candle streamBtc(Instant open) {
        Instant now = clock.instant();
        clock.set(open.plus(M5));
        btc.tradeUntilNow();
        Candle finalState = btc.m5At(open);
        clock.set(now);
        stream.listener.onUpdate(finalState);
        return finalState;
    }

    @Test
    void warmsUpEveryMarketBeforeConnectingTheStream_thenSchedulesTheSweepAndTheCleanup() {
        runner.start();

        assertThat(stream.btcM5AtConnect).isPositive();
        assertThat(stream.markets).containsExactly(BTC, ETH);
        assertThat(worker.periodic).extracting(Map.Entry::getValue)
                .containsExactly(Duration.ofSeconds(1), Duration.ofHours(6));
        assertThat(runner.isRunning()).isTrue();
    }

    @Test
    void aClosedCandleIsStoredWhenTheClockClosesIt() {
        runner.start();
        stream.listener.onConnected();
        btc.calls.clear();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plus(M5).minusSeconds(1));
        tradeUntilNow();
        streamBtc(open);
        // jeszcze trwa — nic sie nie zapisuje
        clock.set(open.plus(M5).plus(GRACE).minusSeconds(1));
        sweep();
        assertThat(service.lastM5(BTC)).contains(open.minus(M5));

        clock.set(open.plus(M5).plus(GRACE));
        tradeUntilNow();
        sweep();

        assertThat(service.lastM5(BTC)).contains(open);
        assertThat(repository.all(BTC.symbol(), Timeframe.M5)).last().isEqualTo(btc.m5At(open));
        assertThat(btc.calls).as("swieca ze strumienia nie kosztuje zapytania").noneMatch(c -> c.startsWith("M5 from 2026-11-28T13:45"));
    }

    @Test
    void anUpdateOfTheNextCandleStoresThePreviousOneAtOnce() {
        runner.start();
        stream.listener.onConnected();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plus(M5).plusSeconds(1));
        tradeUntilNow();
        streamBtc(open);
        clock.set(open.plus(M5.multipliedBy(2)).plusSeconds(1));
        tradeUntilNow();

        streamBtc(open.plus(M5));

        assertThat(service.lastM5(BTC)).contains(open);
    }

    @Test
    void everyUpdateReachesTheLiveListener_beforeItIsKnownToBeClosed() {
        List<Candle> live = new ArrayList<>();
        runner = new CandleCollectionRunner(service, new CandleStreamTracker(GRACE), stream, List.of(BTC, ETH), worker,
                clock, Duration.ofSeconds(1), Duration.ofHours(6), GRACE, live::add);
        runner.start();
        stream.listener.onConnected();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plus(M5).minusSeconds(1));
        tradeUntilNow();

        Candle update = streamBtc(open);

        assertThat(live).containsExactly(update);
        assertThat(service.lastM5(BTC)).as("jeszcze trwa").contains(open.minus(M5));
    }

    @Test
    void aFailingLiveListenerDoesNotStopTheCandleFromClosing() {
        runner = new CandleCollectionRunner(service, new CandleStreamTracker(GRACE), stream, List.of(BTC, ETH), worker,
                clock, Duration.ofSeconds(1), Duration.ofHours(6), GRACE, update -> {
                    throw new IllegalStateException("alerty cenowe padly");
                });
        runner.start();
        stream.listener.onConnected();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plus(M5).plusSeconds(1));
        tradeUntilNow();
        streamBtc(open);
        clock.set(open.plus(M5.multipliedBy(2)).plusSeconds(1));
        tradeUntilNow();

        streamBtc(open.plus(M5));

        assertThat(service.lastM5(BTC)).contains(open);
    }

    @Test
    void afterADisconnectTheStaleCandleIsDropped_andTheGapIsFetchedOnceReconnected() {
        runner.start();
        stream.listener.onConnected();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plusSeconds(60));
        tradeUntilNow();
        streamBtc(open);

        stream.listener.onDisconnected();
        clock.set(Instant.parse("2026-11-28T14:20:07Z"));
        tradeUntilNow();
        btc.calls.clear();
        sweep();
        assertThat(btc.calls).as("bez polaczenia przeglad nic nie robi").isEmpty();
        assertThat(service.lastM5(BTC)).contains(open.minus(M5));

        stream.listener.onConnected();
        sweep();

        assertThat(btc.calls).containsExactly("M5 from " + open);
        // 14:20:07: ostatnia zamknieta M5 to 14:15-14:20.
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T14:15:00Z"));
        assertThat(repository.all(BTC.symbol(), Timeframe.M5)).last().isEqualTo(btc.m5At(Instant.parse("2026-11-28T14:15:00Z")));
    }

    @Test
    void aSilentMarketIsFilledFromHistory_atMostOncePerFiveMinuteCandle() {
        runner.start();
        stream.listener.onConnected();
        clock.set(Instant.parse("2026-11-28T13:55:06Z"));
        tradeUntilNow();
        btc.calls.clear();

        sweep();
        sweep();
        clock.set(Instant.parse("2026-11-28T13:57:00Z"));
        sweep();

        assertThat(btc.calls).hasSize(1);
        clock.set(Instant.parse("2026-11-28T14:05:06Z"));
        tradeUntilNow();
        sweep();
        assertThat(btc.calls).hasSize(2);
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T14:00:00Z"));
    }

    @Test
    void aMarketWhoseWarmUpFailed_isIgnoredUntilARetryAMinuteLaterSucceeds() {
        eth.failuresLeft = 1;
        runner.start();
        stream.listener.onConnected();
        assertThat(service.lastM5(ETH)).isEmpty();

        clock.advance(Duration.ofSeconds(30));
        sweep();
        assertThat(service.lastM5(ETH)).isEmpty();

        clock.advance(Duration.ofSeconds(31));
        tradeUntilNow();
        sweep();

        assertThat(service.lastM5(ETH)).isPresent();
        assertThat(service.lastM5(BTC)).isPresent();
    }

    @Test
    void anUpdateForAMarketThatIsNotReadyIsIgnored() {
        eth.failuresLeft = 1;
        runner.start();
        stream.listener.onConnected();
        Instant open = Instant.parse("2026-11-28T13:45:00Z");
        clock.set(open.plus(M5).plusSeconds(1));
        eth.tradeUntilNow();

        stream.listener.onUpdate(eth.m5At(open));
        stream.listener.onUpdate(eth.m5At(open.minus(M5)));

        assertThat(repository.all(ETH.symbol(), Timeframe.M5)).isEmpty();
    }

    @Test
    void aFailureWhileProcessingDoesNotStopTheNextSweep() {
        runner.start();
        stream.listener.onConnected();
        clock.set(Instant.parse("2026-11-28T13:55:06Z"));
        tradeUntilNow();
        btc.failuresLeft = 1;

        sweep();
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T13:40:00Z"));

        clock.set(Instant.parse("2026-11-28T14:00:06Z"));
        tradeUntilNow();
        sweep();
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T13:55:00Z"));
    }

    @Test
    void theCleanupTaskAppliesTheRetention() {
        runner.start();
        clock.set(Instant.parse("2026-12-26T00:00:00Z"));

        worker.periodic.get(1).getKey().run();

        assertThat(repository.all(BTC.symbol(), Timeframe.M5).get(0).openTime())
                .isEqualTo(Instant.parse("2026-11-26T00:00:00Z"));
    }

    @Test
    void withNoMarketsConfiguredNothingConnects() {
        CandleCollectionRunner empty = runner(List.of());

        empty.start();

        assertThat(stream.listener).isNull();
        assertThat(worker.periodic).isEmpty();
    }

    @Test
    void aMessageThatArrivesAfterStopIsDropped_withoutTouchingTheClosedWorker() {
        // Na zywo (2026-11-28): wiadomosc w drodze trafiala po stop() do zamknietego watku i
        // konczyla sie RejectedExecutionException w logu.
        runner.start();
        CandleStream.Listener listener = stream.listener;
        runner.stop();
        CandleCollectionRunner.Worker rejecting = new CandleCollectionRunner.Worker() {
            @Override
            public void execute(Runnable task) {
                throw new java.util.concurrent.RejectedExecutionException("closed");
            }

            @Override
            public void every(Runnable task, Duration initialDelay, Duration period) {
            }

            @Override
            public void shutdown() {
            }
        };
        CandleCollectionRunner stopped = new CandleCollectionRunner(service, new CandleStreamTracker(GRACE), stream,
                List.of(BTC), rejecting, clock, Duration.ofSeconds(1), Duration.ofHours(6), GRACE);

        listener.onUpdate(btc.m5At(Instant.parse("2026-11-28T13:40:00Z")));
        stopped.onUpdate(btc.m5At(Instant.parse("2026-11-28T13:40:00Z")));
        stopped.onConnected();
        stopped.onDisconnected();

        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T13:40:00Z"));
    }

    @Test
    void aRejectedTaskWhileRunningIsSwallowedToo() {
        CandleCollectionRunner.Worker rejectingAfterStart = new CandleCollectionRunner.Worker() {
            boolean started;

            @Override
            public void execute(Runnable task) {
                if (started) {
                    throw new java.util.concurrent.RejectedExecutionException("closed");
                }
                started = true;
                task.run();
            }

            @Override
            public void every(Runnable task, Duration initialDelay, Duration period) {
            }

            @Override
            public void shutdown() {
            }
        };
        CandleCollectionRunner r = new CandleCollectionRunner(service, new CandleStreamTracker(GRACE), stream,
                List.of(BTC), rejectingAfterStart, clock, Duration.ofSeconds(1), Duration.ofHours(6), GRACE);
        r.start();

        stream.listener.onUpdate(btc.m5At(Instant.parse("2026-11-28T13:40:00Z")));

        assertThat(r.isRunning()).isTrue();
    }

    @Test
    void stopClosesTheStreamAndTheWorker() {
        runner.start();

        runner.stop();

        assertThat(stream.closed).isTrue();
        assertThat(worker.shutDown).isTrue();
        assertThat(runner.isRunning()).isFalse();
    }
}
