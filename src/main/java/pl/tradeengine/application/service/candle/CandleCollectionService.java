package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleAggregator;
import pl.tradeengine.domain.model.candle.CandleAggregator.AggregatedCandle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleRepository;
import pl.tradeengine.domain.port.candle.CandleSource;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Zbiera świece rynków do bazy: rozgrzewka przy starcie, potem każda zamknięta M5 ze strumienia
 * i wszystko, co się z niej składa. Etap 2 migracji z TradingView — <b>nie emituje żadnych
 * zdarzeń</b>, tylko zbiera.
 *
 * <p>Interwały są stałe, nie z konfiguracji: M5 to baza i bieżąca cena, M15…D1 składamy z M5 (a
 * przy pierwszym uruchomieniu pobieramy natywnie z historią), D2, D3 i W1 składamy z D1. Natywne
 * świece wyższych interwałów są potrzebne tylko tam, gdzie M5 nie wystarczy: przy pierwszym
 * starcie (M5 sięga 17 dni wstecz) i jako zamiennik świecy złożonej z dziurą.
 *
 * <p>Nie jest bezpieczna wątkowo: wszystkie metody wywołuje jeden wątek
 * ({@code CandleCollectionRunner}).
 */
public class CandleCollectionService {

    private static final Logger log = LoggerFactory.getLogger(CandleCollectionService.class);

    public static final Timeframe BASE = Timeframe.M5;
    public static final List<Timeframe> FROM_M5 = List.of(Timeframe.M15, Timeframe.M30, Timeframe.H1,
            Timeframe.H2, Timeframe.H4, Timeframe.H8, Timeframe.H12, Timeframe.D1);
    public static final List<Timeframe> FROM_D1 = List.of(Timeframe.D2, Timeframe.D3, Timeframe.W1);

    private final CandleRepository repository;
    private final CandleSource source;
    private final Clock clock;
    private final int historyCandles;
    private final Map<Timeframe, Duration> retention;
    private final ClosedCandleListener listener;
    private final int warmUpCandles;
    private final Map<Symbol, MarketState> states = new HashMap<>();

    public CandleCollectionService(CandleRepository repository, CandleSource source, Clock clock,
                                   int historyCandles, Map<Timeframe, Duration> retention) {
        this(repository, source, clock, historyCandles, retention, ClosedCandleListener.NONE, 0);
    }

    /**
     * @param listener      dostaje historię po rozgrzewce rynku ({@code warmUpCandles} świec na interwał)
     *                      i potem każdą zamkniętą świecę
     */
    public CandleCollectionService(CandleRepository repository, CandleSource source, Clock clock,
                                   int historyCandles, Map<Timeframe, Duration> retention,
                                   ClosedCandleListener listener, int warmUpCandles) {
        this.repository = repository;
        this.source = source;
        this.clock = clock;
        this.historyCandles = historyCandles;
        this.retention = Map.copyOf(retention);
        this.listener = listener;
        this.warmUpCandles = warmUpCandles;
    }

    /**
     * Doprowadza bazę rynku do teraz i przygotowuje składanie na żywo. Przy pierwszym starcie
     * pobiera historię natywnie ({@code historyCandles} świec na interwał); później tylko brakujące
     * M5, a wyższe interwały składa z M5 zapisanych w bazie.
     */
    public void catchUp(Market market) {
        Instant now = clock.instant();
        Symbol symbol = market.symbol();

        Optional<Instant> lastStoredM5 = repository.latestOpenTime(symbol, BASE);
        Instant m5From = lastStoredM5
                .map(last -> last.plus(BASE.getDuration()))
                .orElseGet(() -> historyStart(BASE, now));
        List<Candle> fetchedM5 = source.fetchClosed(market, BASE, m5From);
        repository.saveAll(fetchedM5);

        // Od kiedy M5 w bazie idą bez przerwy aż do teraz. Po przestoju dłuższym niż historia
        // źródła (17 dni) pierwsza pobrana M5 jest późniejsza niż ta, o którą prosiliśmy — świece
        // wyższych interwałów z tej dziury nie złożyłyby się wcale, bo nie byłoby z czego.
        Optional<Instant> m5ContinuousFrom = lastStoredM5.isPresent() && !fetchedM5.isEmpty()
                && fetchedM5.get(0).openTime().isAfter(m5From)
                ? Optional.of(fetchedM5.get(0).openTime())
                : repository.earliestOpenTime(symbol, BASE);
        for (Timeframe tf : FROM_M5) {
            Optional<Instant> last = repository.latestOpenTime(symbol, tf);
            if (last.isEmpty()) {
                repository.saveAll(source.fetchClosed(market, tf, historyStart(tf, now)));
                continue;
            }
            Instant next = last.get().plus(tf.getDuration());
            if (m5ContinuousFrom.isPresent() && !m5ContinuousFrom.get().isAfter(next)) {
                rebuildFromM5(market, tf, next);
            } else {
                repository.saveAll(source.fetchClosed(market, tf, next));
            }
        }
        for (Timeframe tf : FROM_D1) {
            rebuildFromD1(market, tf);
        }
        states.put(symbol, primedState(market, now));
        warmUpListener(symbol, now);
    }

    /**
     * Historia dla wskaźników — bez emitowania, także świec zamkniętych w czasie, gdy aplikacja nie
     * działała: alert sprzed restartu byłby spóźniony i mógłby zdublować ten, który już poszedł.
     */
    private void warmUpListener(Symbol symbol, Instant now) {
        if (warmUpCandles <= 0) {
            return;
        }
        for (Timeframe tf : collectedTimeframes()) {
            Instant from = now.minus(tf.getDuration().multipliedBy(warmUpCandles));
            try {
                listener.warmUp(symbol, tf, repository.findFrom(symbol, tf, from));
            } catch (RuntimeException e) {
                log.error("Rozgrzewka wskaznikow {} {} nie udala sie: {}", symbol.code(), tf, e.toString(), e);
            }
        }
    }

    private void notifyListener(Candle candle) {
        try {
            listener.onClosed(candle);
        } catch (RuntimeException e) {
            // Wskaźniki nie mogą zatrzymać zbierania świec — świeca jest już zapisana.
            log.error("Wskazniki na {} {} {} nie policzone: {}", candle.symbol().code(), candle.timeframe(),
                    candle.openTime(), e.toString(), e);
        }
    }

    /**
     * Zamknięta M5 ze strumienia. Gdy przed nią brakuje świec, najpierw dociąga je z historii —
     * a jeśli to się nie uda, wyjątek leci dalej i świeca <em>nie</em> jest przetwarzana: następna
     * spróbuje uzupełnić dziurę razem z nią.
     */
    public void onClosed(Market market, Candle candle) {
        MarketState state = requireState(market);
        if (state.lastM5 != null && !candle.openTime().isAfter(state.lastM5)) {
            return;
        }
        if (state.lastM5 != null) {
            Instant expected = state.lastM5.plus(BASE.getDuration());
            if (candle.openTime().isAfter(expected)) {
                List<Candle> missing = source.fetchClosed(market, BASE, expected).stream()
                        .filter(c -> c.openTime().isBefore(candle.openTime()))
                        .toList();
                log.info("Uzupelniam {} M5 {} przed {}", missing.size(), market.symbol().code(), candle.openTime());
                missing.forEach(c -> process(market, state, c));
            }
        }
        process(market, state, candle);
    }

    /** Dociąga M5 od ostatniej przetworzonej — po zerwaniu strumienia albo gdy rynek milczy. */
    public void fillGap(Market market) {
        MarketState state = requireState(market);
        Instant from = state.lastM5 == null
                ? historyStart(BASE, clock.instant())
                : state.lastM5.plus(BASE.getDuration());
        for (Candle candle : source.fetchClosed(market, BASE, from)) {
            if (state.lastM5 == null || candle.openTime().isAfter(state.lastM5)) {
                process(market, state, candle);
            }
        }
    }

    /** Otwarcie ostatniej przetworzonej M5 rynku, puste przed {@link #catchUp}. */
    public Optional<Instant> lastM5(Market market) {
        return Optional.ofNullable(states.get(market.symbol())).map(state -> state.lastM5);
    }

    /** Usuwa świece starsze niż retencja ich interwału; zwraca liczbę usuniętych. */
    public int prune() {
        Instant now = clock.instant();
        int deleted = 0;
        for (Map.Entry<Timeframe, Duration> entry : retention.entrySet()) {
            deleted += repository.deleteOlderThan(entry.getKey(), now.minus(entry.getValue()));
        }
        return deleted;
    }

    private void process(Market market, MarketState state, Candle m5) {
        repository.saveAll(List.of(m5));
        state.lastM5 = m5.openTime();
        notifyListener(m5);
        for (AggregatedCandle aggregated : state.fromM5.add(m5)) {
            Optional<Candle> higher = trustworthy(market, aggregated);
            if (higher.isEmpty()) {
                continue;
            }
            repository.saveAll(List.of(higher.get()));
            notifyListener(higher.get());
            if (higher.get().timeframe() == Timeframe.D1) {
                for (AggregatedCandle derived : state.fromD1.add(higher.get())) {
                    if (derived.complete()) {
                        repository.saveAll(List.of(derived.candle()));
                        notifyListener(derived.candle());
                    } else {
                        log.warn("Pomijam niepelna {} {} {} — brakuje D1", derived.candle().timeframe(),
                                market.symbol().code(), derived.candle().openTime());
                    }
                }
            }
        }
    }

    /** Świeca złożona bez dziur albo — gdy dziura była — natywna z historii. */
    private Optional<Candle> trustworthy(Market market, AggregatedCandle aggregated) {
        if (aggregated.complete()) {
            return Optional.of(aggregated.candle());
        }
        Candle partial = aggregated.candle();
        try {
            Optional<Candle> replacement = source.fetchClosed(market, partial.timeframe(), partial.openTime()).stream()
                    .filter(c -> c.openTime().equals(partial.openTime()))
                    .findFirst();
            if (replacement.isEmpty()) {
                log.warn("Brak natywnej {} {} {} — swieca pominieta", partial.timeframe(),
                        market.symbol().code(), partial.openTime());
            }
            return replacement;
        } catch (RuntimeException e) {
            log.error("Nie udalo sie pobrac natywnej {} {} {}: {}", partial.timeframe(),
                    market.symbol().code(), partial.openTime(), e.toString());
            return Optional.empty();
        }
    }

    private void rebuildFromM5(Market market, Timeframe tf, Instant from) {
        CandleAggregator aggregator = new CandleAggregator(market.symbol(), BASE, List.of(tf));
        List<Candle> built = new ArrayList<>();
        for (Candle m5 : repository.findFrom(market.symbol(), BASE, from)) {
            for (AggregatedCandle aggregated : aggregator.add(m5)) {
                trustworthy(market, aggregated).ifPresent(built::add);
            }
        }
        repository.saveAll(built);
    }

    private void rebuildFromD1(Market market, Timeframe tf) {
        Symbol symbol = market.symbol();
        Optional<Instant> from = repository.latestOpenTime(symbol, tf)
                .map(last -> last.plus(tf.getDuration()))
                .or(() -> repository.earliestOpenTime(symbol, Timeframe.D1).map(first -> CandleBuckets.bucketStart(tf, first)));
        if (from.isEmpty()) {
            return;
        }
        CandleAggregator aggregator = new CandleAggregator(symbol, Timeframe.D1, List.of(tf));
        List<Candle> built = new ArrayList<>();
        for (Candle d1 : repository.findFrom(symbol, Timeframe.D1, from.get())) {
            for (AggregatedCandle aggregated : aggregator.add(d1)) {
                if (aggregated.complete()) {
                    built.add(aggregated.candle());
                }
            }
        }
        repository.saveAll(built);
    }

    /**
     * Składanie na żywo zaczyna w środku dnia i tygodnia, więc agregatory dostają z bazy świece
     * bieżących, jeszcze otwartych okresów — to, co z nich wyjdzie, jest już zapisane.
     */
    private MarketState primedState(Market market, Instant now) {
        Symbol symbol = market.symbol();
        MarketState state = new MarketState(
                new CandleAggregator(symbol, BASE, FROM_M5),
                new CandleAggregator(symbol, Timeframe.D1, FROM_D1));
        repository.findFrom(symbol, BASE, CandleBuckets.bucketStart(Timeframe.D1, now)).forEach(state.fromM5::add);
        Instant derivedFrom = FROM_D1.stream()
                .map(tf -> CandleBuckets.bucketStart(tf, now))
                .min(Instant::compareTo)
                .orElseThrow();
        repository.findFrom(symbol, Timeframe.D1, derivedFrom).forEach(state.fromD1::add);
        state.lastM5 = repository.latestOpenTime(symbol, BASE).orElse(null);
        return state;
    }

    private MarketState requireState(Market market) {
        MarketState state = states.get(market.symbol());
        if (state == null) {
            throw new IllegalStateException("Rynek " + market.symbol().code() + " nie przeszedl rozgrzewki");
        }
        return state;
    }

    private Instant historyStart(Timeframe tf, Instant now) {
        return CandleBuckets.bucketStart(tf, now.minus(tf.getDuration().multipliedBy(historyCandles)));
    }

    /** Stan składania jednego rynku na żywo. */
    private static final class MarketState {
        private final CandleAggregator fromM5;
        private final CandleAggregator fromD1;
        private Instant lastM5;

        private MarketState(CandleAggregator fromM5, CandleAggregator fromD1) {
            this.fromM5 = fromM5;
            this.fromD1 = fromD1;
        }
    }

    /** Wszystkie interwały, które usługa zapisuje — do logów i testów. */
    public static List<Timeframe> collectedTimeframes() {
        return Stream.of(List.of(BASE), FROM_M5, FROM_D1).flatMap(List::stream).toList();
    }
}
