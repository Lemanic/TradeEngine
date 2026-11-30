package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.candle.Market;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Usluga zbierania swiec na gieldzie-atrapie z prawdziwymi wymiarami Hyperliquid: 5000 swiec
 * historii na interwal, rynek notowany od 2026-11-01, start w sobote 2026-11-28 13:47 UTC.
 *
 * <p>Najwazniejsza wlasnosc, sprawdzana w prawie kazdym tescie: co trafilo do bazy jest
 * identyczne z natywnymi swiecami gieldy, niezaleznie od drogi (pobrane natywnie, zlozone z M5
 * w bazie, zlozone na zywo, zastapione natywna po dziurze).
 */
class CandleCollectionServiceTest {

    private static final Market BTC = new Market("BTC", new Symbol("BTCUSDT"), BigDecimal.ONE);
    private static final Instant LISTED = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant START = Instant.parse("2026-11-28T13:47:00Z");
    private static final Duration M5 = Duration.ofMinutes(5);

    private MutableClock clock;
    private InMemoryCandleRepository repository;
    private FakeCandleExchange exchange;
    private CandleCollectionService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(START);
        repository = new InMemoryCandleRepository();
        exchange = new FakeCandleExchange(BTC, clock, LISTED, 5000);
        exchange.tradeUntilNow();
        service = newService();
    }

    private CandleCollectionService newService() {
        return new CandleCollectionService(repository, exchange, clock, 5000,
                Map.of(Timeframe.M5, Duration.ofDays(30), Timeframe.M15, Duration.ofDays(365),
                        Timeframe.M30, Duration.ofDays(365)));
    }

    /** Przesuwa czas o jedna M5 i oddaje usludze swiece, ktora wlasnie sie zamknela — jak strumien. */
    private Candle closeNextM5() {
        Instant open = service.lastM5(BTC).orElseThrow().plus(M5);
        clock.set(open.plus(M5).plusSeconds(5));
        exchange.tradeUntilNow();
        Candle closed = exchange.m5At(open);
        service.onClosed(BTC, closed);
        return closed;
    }

    private void liveUntil(Instant instant) {
        while (service.lastM5(BTC).orElseThrow().plus(M5.multipliedBy(2)).isBefore(instant.plusSeconds(1))) {
            closeNextM5();
        }
    }

    private void assertMatchesTheExchange(Timeframe tf) {
        assertThat(repository.all(BTC.symbol(), tf)).as(tf.name()).isEqualTo(exchange.nativeCandles(tf));
    }

    /** Oczekiwane D2/D3/W1: pelne okresy z natywnych D1, grupowane niezaleznie od agregatora. */
    private List<Candle> expectedFromD1(Timeframe tf) {
        Map<Instant, List<Candle>> buckets = new LinkedHashMap<>();
        for (Candle d1 : exchange.nativeCandles(Timeframe.D1)) {
            buckets.computeIfAbsent(CandleBuckets.bucketStart(tf, d1.openTime()), k -> new ArrayList<>()).add(d1);
        }
        long days = tf.getDuration().toDays();
        List<Candle> out = new ArrayList<>();
        buckets.forEach((start, d1s) -> {
            if (d1s.size() == days) {
                out.add(new Candle(BTC.symbol(), tf, start, d1s.get(0).open(),
                        d1s.stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow(),
                        d1s.stream().map(Candle::low).reduce(BigDecimal::min).orElseThrow(),
                        d1s.get(d1s.size() - 1).close(),
                        d1s.stream().map(Candle::volume).reduce(BigDecimal.ZERO, BigDecimal::add)));
            }
        });
        return out;
    }

    // --- pierwsze uruchomienie ---

    @Test
    void firstRun_takesHistoryNativelyForEveryTimeframeFromM5ToD1_once() {
        service.catchUp(BTC);

        assertThat(exchange.calls).extracting(c -> c.substring(0, c.indexOf(' ')))
                .containsExactly("M5", "M15", "M30", "H1", "H2", "H4", "H8", "H12", "D1");
        for (Timeframe tf : CandleCollectionService.FROM_M5) {
            assertMatchesTheExchange(tf);
        }
    }

    @Test
    void firstRun_keepsAsMuchM5AsTheExchangeHas_upToTheLastClosedCandle() {
        service.catchUp(BTC);

        List<Candle> m5 = repository.all(BTC.symbol(), Timeframe.M5);
        assertThat(m5).hasSize(5000);
        // 13:47: swieca 13:40 zamknieta o 13:45, swieca 13:45 jeszcze trwa.
        assertThat(m5.get(m5.size() - 1).openTime()).isEqualTo(Instant.parse("2026-11-28T13:40:00Z"));
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T13:40:00Z"));
    }

    @Test
    void firstRun_buildsD2D3AndMondayWeeksFromTheDailyCandles_skippingThePartialFirstPeriod() {
        service.catchUp(BTC);

        for (Timeframe tf : CandleCollectionService.FROM_D1) {
            assertThat(repository.all(BTC.symbol(), tf)).as(tf.name()).isEqualTo(expectedFromD1(tf)).isNotEmpty();
        }
        // Notowania od niedzieli 1.11: tydzien 26.10 jest niepelny i go nie ma; pierwszy jest 2.11.
        assertThat(repository.all(BTC.symbol(), Timeframe.W1)).extracting(Candle::openTime).containsExactly(
                Instant.parse("2026-11-02T00:00:00Z"), Instant.parse("2026-11-09T00:00:00Z"),
                Instant.parse("2026-11-16T00:00:00Z"));
    }

    @Test
    void catchingUpTwiceAtTheSameMoment_asksOnlyForM5TheSecondTime() {
        service.catchUp(BTC);
        int rows = repository.writes.size();
        exchange.calls.clear();

        newService().catchUp(BTC);

        assertThat(exchange.calls).hasSize(1).allMatch(c -> c.startsWith("M5 "));
        for (Timeframe tf : CandleCollectionService.FROM_M5) {
            assertMatchesTheExchange(tf);
        }
        assertThat(repository.writes.size()).isGreaterThanOrEqualTo(rows);
    }

    // --- restart ---

    @Test
    void restartAfterAFewHours_fetchesOnlyTheMissingM5_andBuildsTheRestFromTheDatabase() {
        service.catchUp(BTC);
        clock.advance(Duration.ofHours(3));
        exchange.tradeUntilNow();
        exchange.calls.clear();

        newService().catchUp(BTC);

        assertThat(exchange.calls).containsExactly("M5 from 2026-11-28T13:45:00Z");
        for (Timeframe tf : CandleCollectionService.FROM_M5) {
            assertMatchesTheExchange(tf);
        }
    }

    @Test
    void restartAfterAnOutageLongerThanTheExchangeKeepsM5_takesHigherTimeframesNatively() {
        // 20 dni przerwy > 17,4 dnia historii M5: dni z dziury nie zlozylyby sie z niczego.
        service.catchUp(BTC);
        clock.advance(Duration.ofDays(20));
        exchange.tradeUntilNow();
        exchange.calls.clear();

        newService().catchUp(BTC);

        assertThat(exchange.calls).extracting(c -> c.substring(0, c.indexOf(' ')))
                .containsExactly("M5", "M15", "M30", "H1", "H2", "H4", "H8", "H12", "D1");
        assertMatchesTheExchange(Timeframe.D1);
        assertMatchesTheExchange(Timeframe.H1);
        assertMatchesTheExchange(Timeframe.H4);
        assertThat(repository.all(BTC.symbol(), Timeframe.W1)).isEqualTo(expectedFromD1(Timeframe.W1));
    }

    // --- na zywo ---

    @Test
    void live_buildsEveryHigherTimeframeFromM5_identicalToTheExchange_withoutAnyRequest() {
        service.catchUp(BTC);
        exchange.calls.clear();

        liveUntil(Instant.parse("2026-11-29T00:05:00Z"));

        assertThat(exchange.calls).isEmpty();
        for (Timeframe tf : CandleCollectionService.FROM_M5) {
            assertMatchesTheExchange(tf);
        }
        assertThat(repository.all(BTC.symbol(), Timeframe.D1)).last()
                .satisfies(d1 -> assertThat(d1.openTime()).isEqualTo(Instant.parse("2026-11-28T00:00:00Z")));
    }

    @Test
    void live_closesTheMondayWeekWithSundaysDailyCandle() {
        service.catchUp(BTC);

        liveUntil(Instant.parse("2026-11-30T00:05:00Z"));

        assertThat(repository.all(BTC.symbol(), Timeframe.W1)).extracting(Candle::openTime)
                .endsWith(Instant.parse("2026-11-23T00:00:00Z"));
        assertThat(repository.all(BTC.symbol(), Timeframe.W1)).isEqualTo(expectedFromD1(Timeframe.W1));
        assertThat(repository.all(BTC.symbol(), Timeframe.D2)).isEqualTo(expectedFromD1(Timeframe.D2));
        assertThat(repository.all(BTC.symbol(), Timeframe.D3)).isEqualTo(expectedFromD1(Timeframe.D3));
    }

    @Test
    void live_aMissedCandleIsFetchedBeforeTheOneThatRevealedTheGap() {
        service.catchUp(BTC);
        Instant last = service.lastM5(BTC).orElseThrow();
        // trzy M5 przepadaja w strumieniu, czwarta przychodzi
        clock.set(last.plus(M5.multipliedBy(5)).plusSeconds(5));
        exchange.tradeUntilNow();
        exchange.calls.clear();

        service.onClosed(BTC, exchange.m5At(last.plus(M5.multipliedBy(4))));

        assertThat(exchange.calls).containsExactly("M5 from " + last.plus(M5));
        assertThat(repository.findFrom(BTC.symbol(), Timeframe.M5, last.plus(M5))).extracting(Candle::openTime)
                .containsExactly(last.plus(M5), last.plus(M5.multipliedBy(2)), last.plus(M5.multipliedBy(3)),
                        last.plus(M5.multipliedBy(4)));
        liveUntil(Instant.parse("2026-11-28T16:00:00Z"));
        assertMatchesTheExchange(Timeframe.H1);
    }

    @Test
    void live_whenTheGapCannotBeFilled_nothingIsProcessed_andTheNextCandleRetries() {
        service.catchUp(BTC);
        Instant last = service.lastM5(BTC).orElseThrow();
        clock.set(last.plus(M5.multipliedBy(4)).plusSeconds(5));
        exchange.tradeUntilNow();
        exchange.failuresLeft = 1;

        assertThatThrownBy(() -> service.onClosed(BTC, exchange.m5At(last.plus(M5.multipliedBy(3)))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.lastM5(BTC)).contains(last);

        clock.advance(M5);
        exchange.tradeUntilNow();
        service.onClosed(BTC, exchange.m5At(last.plus(M5.multipliedBy(4))));

        assertThat(service.lastM5(BTC)).contains(last.plus(M5.multipliedBy(4)));
        assertThat(repository.findFrom(BTC.symbol(), Timeframe.M5, last.plus(M5))).hasSize(4);
    }

    @Test
    void live_aBucketWithACandleTheExchangeNeverGave_isReplacedByTheNativeCandle() {
        service.catchUp(BTC);
        exchange.calls.clear();
        Instant hidden = Instant.parse("2026-11-28T14:10:00Z");
        exchange.hideM5(hidden);

        // strumien tez jej nie dowiozl: od 14:10 do 14:15 nie wolamy onClosed
        while (service.lastM5(BTC).orElseThrow().isBefore(hidden.minus(M5))) {
            closeNextM5();
        }
        clock.set(hidden.plus(M5.multipliedBy(2)).plusSeconds(5));
        exchange.tradeUntilNow();
        service.onClosed(BTC, exchange.m5At(hidden.plus(M5)));
        liveUntil(Instant.parse("2026-11-29T00:05:00Z"));

        assertThat(repository.findFrom(BTC.symbol(), Timeframe.M5, hidden.minus(M5)))
                .extracting(Candle::openTime).doesNotContain(hidden);
        for (Timeframe tf : CandleCollectionService.FROM_M5) {
            assertMatchesTheExchange(tf);
        }
        assertThat(exchange.callsFor(Timeframe.M15)).containsExactly("M15 from 2026-11-28T14:00:00Z");
        assertThat(exchange.callsFor(Timeframe.D1)).containsExactly("D1 from 2026-11-28T00:00:00Z");
    }

    @Test
    void live_aDuplicateOrOlderCandleIsIgnored() {
        service.catchUp(BTC);
        Candle closed = closeNextM5();
        int writes = repository.writes.size();

        service.onClosed(BTC, closed);
        service.onClosed(BTC, repository.all(BTC.symbol(), Timeframe.M5).get(0));

        assertThat(repository.writes).hasSize(writes);
    }

    @Test
    void live_refusesAMarketThatWasNotWarmedUp() {
        Candle any = exchange.m5At(Instant.parse("2026-11-28T13:40:00Z"));

        assertThatThrownBy(() -> service.onClosed(BTC, any)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.fillGap(BTC)).isInstanceOf(IllegalStateException.class);
        assertThat(service.lastM5(BTC)).isEmpty();
    }

    // --- uzupelnianie po zerwaniu strumienia ---

    @Test
    void fillGap_bringsTheMarketUpToNow_andBuildsWhatClosedMeanwhile() {
        service.catchUp(BTC);
        clock.set(Instant.parse("2026-11-28T15:02:00Z"));
        exchange.tradeUntilNow();
        exchange.calls.clear();

        service.fillGap(BTC);

        assertThat(exchange.calls).containsExactly("M5 from 2026-11-28T13:45:00Z");
        assertThat(service.lastM5(BTC)).contains(Instant.parse("2026-11-28T14:55:00Z"));
        assertMatchesTheExchange(Timeframe.H1);
    }

    // --- retencja ---

    @Test
    void prune_removesOnlyWhatIsOlderThanItsTimeframesRetention() {
        service.catchUp(BTC);
        int m5Before = repository.all(BTC.symbol(), Timeframe.M5).size();
        int h1Before = repository.all(BTC.symbol(), Timeframe.H1).size();
        clock.set(Instant.parse("2026-12-20T00:00:00Z"));

        int deleted = service.prune();

        // 30 dni wstecz od 20.12 to 20.11: zostaja M5 od 20.11, H1 bez limitu.
        List<Candle> m5 = repository.all(BTC.symbol(), Timeframe.M5);
        assertThat(m5.get(0).openTime()).isEqualTo(Instant.parse("2026-11-20T00:00:00Z"));
        assertThat(deleted).isEqualTo(m5Before - m5.size());
        assertThat(repository.all(BTC.symbol(), Timeframe.H1)).hasSize(h1Before);
    }

    // --- sluchacz zamknietych swiec (wskazniki, etap 3) ---

    /** Zapisuje, co dostal: rozgrzewki (interwal -> liczba swiec) i kolejne zamkniete swiece. */
    private static final class RecordingListener implements pl.tradeengine.domain.port.candle.ClosedCandleListener {
        final Map<Timeframe, List<Candle>> warmUps = new java.util.EnumMap<>(Timeframe.class);
        final List<Candle> closed = new ArrayList<>();
        boolean failOnClose;

        @Override
        public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
            warmUps.put(timeframe, history);
        }

        @Override
        public void onClosed(Candle candle) {
            closed.add(candle);
            if (failOnClose) {
                throw new IllegalStateException("wskaznik sie wywrocil");
            }
        }
    }

    private CandleCollectionService serviceWith(RecordingListener listener) {
        return new CandleCollectionService(repository, exchange, clock, 5000,
                Map.of(Timeframe.M5, Duration.ofDays(30)), listener, 300);
    }

    @Test
    void afterCatchUpTheListenerGetsHistoryForEveryTimeframe_andNothingAsClosed() {
        RecordingListener listener = new RecordingListener();

        serviceWith(listener).catchUp(BTC);

        assertThat(listener.closed).as("rozgrzewka nic nie emituje").isEmpty();
        assertThat(listener.warmUps.keySet()).containsExactlyInAnyOrderElementsOf(CandleCollectionService.collectedTimeframes());
        listener.warmUps.forEach((tf, history) -> {
            assertThat(history).as(tf.name()).hasSizeLessThanOrEqualTo(300).isSortedAccordingTo(
                    java.util.Comparator.comparing(Candle::openTime));
            if (!history.isEmpty()) {
                assertThat(history.get(history.size() - 1)).as(tf.name())
                        .isEqualTo(repository.all(BTC.symbol(), tf).get(repository.all(BTC.symbol(), tf).size() - 1));
            }
        });
        // 300 godzin wstecz od 13:47 to pelne H1 od 14:00 sprzed 12,5 dnia do 12:00 dzis: 299 swiec
        assertThat(listener.warmUps.get(Timeframe.H1)).hasSize(299);
    }

    @Test
    void aRestartWarmsUpWithWhatClosedWhileTheAppWasDown_butEmitsNoneOfIt() {
        service.catchUp(BTC);
        clock.advance(Duration.ofHours(5));
        exchange.tradeUntilNow();
        RecordingListener listener = new RecordingListener();

        serviceWith(listener).catchUp(BTC);

        assertThat(listener.closed).isEmpty();
        assertThat(listener.warmUps.get(Timeframe.H1)).last()
                .satisfies(h1 -> assertThat(h1.openTime()).isEqualTo(Instant.parse("2026-11-28T17:00:00Z")));
    }

    @Test
    void liveEveryStoredCandleReachesTheListener_inTimeOrderPerTimeframe() {
        RecordingListener listener = new RecordingListener();
        CandleCollectionService live = serviceWith(listener);
        live.catchUp(BTC);

        while (live.lastM5(BTC).orElseThrow().isBefore(Instant.parse("2026-11-30T00:00:00Z"))) {
            Instant open = live.lastM5(BTC).orElseThrow().plus(M5);
            clock.set(open.plus(M5).plusSeconds(5));
            exchange.tradeUntilNow();
            live.onClosed(BTC, exchange.m5At(open));
        }

        for (Timeframe tf : CandleCollectionService.collectedTimeframes()) {
            List<Candle> got = listener.closed.stream().filter(c -> c.timeframe() == tf).toList();
            List<Candle> stored = repository.all(BTC.symbol(), tf);
            assertThat(got).as(tf.name()).isSortedAccordingTo(java.util.Comparator.comparing(Candle::openTime));
            assertThat(got).as(tf.name()).doesNotHaveDuplicates();
            assertThat(stored).as(tf.name()).containsAll(got);
        }
        // poniedzialkowa W1 23.11 domknieta niedzielna D1 dociera do sluchacza
        assertThat(listener.closed).anySatisfy(c -> {
            assertThat(c.timeframe()).isEqualTo(Timeframe.W1);
            assertThat(c.openTime()).isEqualTo(Instant.parse("2026-11-23T00:00:00Z"));
        });
        // H1 od 28.11 13:00 (domknieta na zywo o 14:00) do 29.11 23:00: 11 + 24
        assertThat(listener.closed).filteredOn(c -> c.timeframe() == Timeframe.H1).hasSize(35);
    }

    @Test
    void aFailingListenerDoesNotStopTheCollection() {
        RecordingListener listener = new RecordingListener();
        listener.failOnClose = true;
        CandleCollectionService live = serviceWith(listener);
        live.catchUp(BTC);
        Instant open = live.lastM5(BTC).orElseThrow().plus(M5);
        clock.set(open.plus(M5).plusSeconds(5));
        exchange.tradeUntilNow();

        live.onClosed(BTC, exchange.m5At(open));

        assertThat(live.lastM5(BTC)).contains(open);
        assertThat(repository.all(BTC.symbol(), Timeframe.M5)).last().isEqualTo(exchange.m5At(open));
    }

    @Test
    void collectsTheTimeframesTheStrategiesNeed() {
        assertThat(CandleCollectionService.collectedTimeframes()).containsExactly(
                Timeframe.M5, Timeframe.M15, Timeframe.M30, Timeframe.H1, Timeframe.H2, Timeframe.H4,
                Timeframe.H8, Timeframe.H12, Timeframe.D1, Timeframe.D2, Timeframe.D3, Timeframe.W1);
    }
}
