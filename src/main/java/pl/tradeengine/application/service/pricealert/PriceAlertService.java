package pl.tradeengine.application.service.pricealert;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.StoredPriceAlert;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;
import pl.tradeengine.domain.port.pricealert.PriceAlertRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Alerty cenowe: tworzenie, lista i anulowanie z komend oraz sprawdzanie każdej ceny, jaka
 * przychodzi ze świec M5.
 *
 * <p><b>Skąd ceny.</b> Dwie drogi, obie z tego samego zbierania świec:
 * <ul>
 *     <li>{@link #onLiveUpdate} — każda aktualizacja trwającej M5 ze strumienia, czyli w praktyce
 *     każda transakcja. Niesie high/low od otwarcia świecy, więc łapie też knot, sekundy po nim;</li>
 *     <li>{@link #closedCandles()} — zamknięte M5, także te dociągnięte przez REST po
 *     zerwaniu strumienia albo po restarcie. Dzięki nim alert z czasu przerwy przychodzi spóźniony,
 *     ale nie przepada.</li>
 * </ul>
 * Ta sama świeca bywa sprawdzona kilka razy (na żywo, a potem zamknięta) — bez skutku, bo alert
 * jest jednorazowy i po odpaleniu znika z pamięci.
 *
 * <p><b>Tylko ceny po utworzeniu.</b> High/low świecy obejmują cały jej czas, także sprzed
 * utworzenia alertu — knot sprzed minuty odpaliłby alert od razu. Dlatego:
 * <ul>
 *     <li>świeca zamknięta przed utworzeniem nie liczy się wcale;</li>
 *     <li>świeca otwarta po utworzeniu liczy się cała;</li>
 *     <li>świeca trwająca w chwili utworzenia liczy się zamknięciem, a high/low tylko wtedy, gdy
 *     przekroczyły stan z chwili utworzenia ({@link Watched#baseline}) — nowy szczyt musiał paść
 *     później. Bez tego stanu (restart, brak aktualizacji tej świecy) — tylko zamknięciem.</li>
 * </ul>
 *
 * <p>Wywoływany z dwóch wątków: zbierania świec i bota Telegrama — stąd {@code synchronized}.
 * Wysyłka idzie na wątku świec, jak alerty strategii ze świec.
 */
public class PriceAlertService {

    private static final Logger log = LoggerFactory.getLogger(PriceAlertService.class);

    /** Cena starsza niż to nie ustala kierunku: poziom mógł już zostać przecięty. */
    static final Duration MAX_PRICE_AGE = Duration.ofMinutes(15);
    /** Poziom dalej niż tyle razy od ceny to prawie na pewno literówka (przecinek, zero, kPEPE w tysiącach). */
    static final BigDecimal IMPLAUSIBLE_FACTOR = BigDecimal.TEN;
    private static final Duration RELOAD_RETRY = Duration.ofMinutes(1);

    /** Wynik próby utworzenia alertu — każdy przypadek ma własną odpowiedź w komendzie. */
    public sealed interface CreateResult {
    }

    public record Created(PriceAlert alert, String marketName, Duration priceAge) implements CreateResult {
    }

    public record UnknownMarket(String input, Set<String> known) implements CreateResult {
    }

    public record NoPrice(String marketName) implements CreateResult {
    }

    public record AlreadyThere(String marketName, BigDecimal price) implements CreateResult {
    }

    public record Implausible(String marketName, BigDecimal target, BigDecimal price) implements CreateResult {
    }

    /** Wynik anulowania jednego numeru. */
    public sealed interface CancelResult {
    }

    public record Cancelled(PriceAlert alert, String marketName) implements CancelResult {
    }

    public record NotFound(long id) implements CancelResult {
    }

    public record AlreadyTriggered(long id, Instant at) implements CancelResult {
    }

    public record AlreadyCancelled(long id) implements CancelResult {
    }

    /** Aktywny alert do listy; {@code currentPrice} puste, gdy nie ma świeżej ceny. */
    public record ActiveAlert(PriceAlert alert, String marketName, Optional<BigDecimal> currentPrice) {
    }

    /** Aktywny alert w pamięci, z high/low trwającej świecy z chwili utworzenia (albo bez). */
    private record Watched(PriceAlert alert, Candle baseline) {
    }

    private record LastPrice(BigDecimal price, Instant observedAt) {
    }

    private final PriceAlertRepository repository;
    private final NotificationPublisher publisher;
    private final MarketNames names;
    private final Map<Symbol, Market> markets = new HashMap<>();
    private final Clock clock;

    private final Map<Symbol, LastPrice> lastPrices = new HashMap<>();
    private final Map<Symbol, Candle> liveCandles = new HashMap<>();
    private Map<Symbol, List<Watched>> active;
    private Instant nextLoadAttempt = Instant.MIN;

    public PriceAlertService(PriceAlertRepository repository, NotificationPublisher publisher, List<Market> markets,
                             Clock clock) {
        this.repository = repository;
        this.publisher = publisher;
        this.names = new MarketNames(markets);
        markets.forEach(market -> this.markets.put(market.symbol(), market));
        this.clock = clock;
    }

    public synchronized CreateResult create(String marketInput, BigDecimal target, String note) {
        Optional<Market> resolved = names.resolve(marketInput);
        if (resolved.isEmpty()) {
            return new UnknownMarket(marketInput, names.displayNames());
        }
        Market market = resolved.get();
        String name = MarketNames.shortName(market);
        Instant now = clock.instant();

        LastPrice last = lastPrices.get(market.symbol());
        if (last == null || Duration.between(last.observedAt(), now).compareTo(MAX_PRICE_AGE) > 0) {
            return new NoPrice(name);
        }
        BigDecimal price = last.price();
        Optional<PriceAlertDirection> direction = PriceAlertDirection.of(target, price);
        if (direction.isEmpty()) {
            return new AlreadyThere(name, price);
        }
        if (target.compareTo(price.multiply(IMPLAUSIBLE_FACTOR)) > 0
                || target.multiply(IMPLAUSIBLE_FACTOR).compareTo(price) < 0) {
            return new Implausible(name, target, price);
        }
        Map<Symbol, List<Watched>> alerts = loadedOrNull();
        if (alerts == null) {
            throw new IllegalStateException("Nie udalo sie wczytac aktywnych alertow cenowych");
        }

        PriceAlert alert = repository.create(market.symbol(), target, direction.get(), note, price, now);
        Candle live = liveCandles.get(market.symbol());
        Candle baseline = live != null && live.openTime().equals(CandleBuckets.bucketStart(Timeframe.M5, now))
                ? live
                : null;
        alerts.computeIfAbsent(market.symbol(), s -> new ArrayList<>()).add(new Watched(alert, baseline));
        log.info("Alert cenowy #{} {} {} {} (cena {})", alert.id(), name, direction.get(), target, price);
        return new Created(alert, name, Duration.between(last.observedAt(), now));
    }

    /** Aktywne alerty w kolejności numerów, z bieżącą ceną, jeśli jest świeża. */
    public synchronized List<ActiveAlert> active() {
        Map<Symbol, List<Watched>> alerts = loadedOrNull();
        if (alerts == null) {
            throw new IllegalStateException("Nie udalo sie wczytac aktywnych alertow cenowych");
        }
        Instant now = clock.instant();
        return alerts.values().stream()
                .flatMap(List::stream)
                .map(Watched::alert)
                .sorted(Comparator.comparingLong(PriceAlert::id))
                .map(alert -> new ActiveAlert(alert, marketName(alert), freshPrice(alert.symbol(), now)))
                .toList();
    }

    /**
     * Anuluje alert. Aktywny znika z obserwacji od razu — pod tą samą blokadą co sprawdzanie cen,
     * więc alert albo odpali, albo zostanie anulowany, nigdy jedno i drugie. Numer nieaktywny
     * dostaje odpowiedź, co się z nim stało.
     */
    public synchronized CancelResult cancel(long id) {
        Map<Symbol, List<Watched>> alerts = loadedOrNull();
        if (alerts == null) {
            throw new IllegalStateException("Nie udalo sie wczytac aktywnych alertow cenowych");
        }
        Instant now = clock.instant();
        for (List<Watched> watched : alerts.values()) {
            for (Watched entry : watched) {
                if (entry.alert().id() == id) {
                    repository.markCancelled(id, now);
                    watched.remove(entry);
                    log.info("Alert cenowy #{} anulowany", id);
                    return new Cancelled(entry.alert(), marketName(entry.alert()));
                }
            }
        }
        Optional<StoredPriceAlert> stored = repository.findById(id);
        if (stored.isEmpty()) {
            return new NotFound(id);
        }
        return switch (stored.get().status()) {
            case TRIGGERED -> new AlreadyTriggered(id, stored.get().closedAt());
            case CANCELLED -> new AlreadyCancelled(id);
            // Aktywny w bazie, a nie w pamięci: odpalił, ale zapis odpalenia się nie udał (patrz
            // fire). Wiadomość już poszła — oznaczamy go, żeby nie wrócił po restarcie.
            case ACTIVE -> {
                repository.markCancelled(id, now);
                yield new Cancelled(stored.get().alert(), marketName(stored.get().alert()));
            }
        };
    }

    private Optional<BigDecimal> freshPrice(Symbol symbol, Instant now) {
        LastPrice last = lastPrices.get(symbol);
        if (last == null || Duration.between(last.observedAt(), now).compareTo(MAX_PRICE_AGE) > 0) {
            return Optional.empty();
        }
        return Optional.of(last.price());
    }

    private String marketName(PriceAlert alert) {
        Market market = markets.get(alert.symbol());
        return market != null ? MarketNames.shortName(market) : alert.symbol().code();
    }

    /** Aktualizacja trwającej M5 ze strumienia. */
    public synchronized void onLiveUpdate(Candle update) {
        if (update.timeframe() != Timeframe.M5) {
            return;
        }
        liveCandles.put(update.symbol(), update);
        lastPrices.put(update.symbol(), new LastPrice(update.close(), clock.instant()));
        check(update, true);
    }

    /**
     * Odbiorca zamkniętych świec dla zbierania. Osobny obiekt, nie sam serwis: serwis jest beanem,
     * a drugi bean typu {@link ClosedCandleListener} obok tego z {@code MarketDataConfig}
     * rozjechałby wstrzykiwanie w {@code CandleCollectionService}.
     *
     * <p>Rozgrzewka też jest sprawdzana — inaczej niż we wskaźnikach. Tam alert sprzed restartu
     * byłby spóźnionym sygnałem wejścia; tu „cena dotknęła poziomu, gdy aplikacja leżała” to
     * dokładnie ta informacja, na którą czekasz.
     */
    public ClosedCandleListener closedCandles() {
        return closedCandles;
    }

    private final ClosedCandleListener closedCandles = new ClosedCandles();

    private final class ClosedCandles implements ClosedCandleListener {

        @Override
        public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
            if (timeframe == Timeframe.M5) {
                history.forEach(PriceAlertService.this::closed);
            }
        }

        @Override
        public void onClosed(Candle candle) {
            if (candle.timeframe() == Timeframe.M5) {
                closed(candle);
            }
        }

        @Override
        public String toString() {
            return "PriceAlerts";
        }
    }

    private synchronized void closed(Candle candle) {
        LastPrice last = lastPrices.get(candle.symbol());
        if (last == null || candle.closeTime().isAfter(last.observedAt())) {
            lastPrices.put(candle.symbol(), new LastPrice(candle.close(), candle.closeTime()));
        }
        check(candle, false);
    }

    private void check(Candle candle, boolean live) {
        Map<Symbol, List<Watched>> alerts = loadedOrNull();
        if (alerts == null) {
            return;
        }
        List<Watched> watched = alerts.get(candle.symbol());
        if (watched == null || watched.isEmpty()) {
            return;
        }
        for (Watched entry : List.copyOf(watched)) {
            reachedPrice(entry, candle).ifPresent(price -> {
                watched.remove(entry);
                fire(entry.alert(), price, candle, live);
            });
        }
    }

    /** Najdalsza cena po utworzeniu alertu w jego kierunku — jeśli dotknęła poziomu. */
    static Optional<BigDecimal> reachedPrice(PriceAlert alert, Candle baseline, Candle candle) {
        Instant created = alert.createdAt();
        if (!candle.closeTime().isAfter(created)) {
            return Optional.empty();
        }
        List<BigDecimal> prices = new ArrayList<>();
        prices.add(candle.close());
        if (!candle.openTime().isBefore(created)) {
            prices.add(candle.high());
            prices.add(candle.low());
        } else if (baseline != null && baseline.openTime().equals(candle.openTime())) {
            if (candle.high().compareTo(baseline.high()) > 0) {
                prices.add(candle.high());
            }
            if (candle.low().compareTo(baseline.low()) < 0) {
                prices.add(candle.low());
            }
        }
        BigDecimal furthest = alert.direction() == PriceAlertDirection.ABOVE
                ? prices.stream().max(BigDecimal::compareTo).orElseThrow()
                : prices.stream().min(BigDecimal::compareTo).orElseThrow();
        return alert.direction().reachedBy(furthest, alert.target()) ? Optional.of(furthest) : Optional.empty();
    }

    private static Optional<BigDecimal> reachedPrice(Watched entry, Candle candle) {
        return reachedPrice(entry.alert(), entry.baseline(), candle);
    }

    private void fire(PriceAlert alert, BigDecimal price, Candle candle, boolean live) {
        Instant now = clock.instant();
        try {
            repository.markTriggered(alert.id(), now, price);
        } catch (RuntimeException e) {
            // Wiadomość i tak idzie: alert nadmiarowy po restarcie jest lepszy niż przemilczany.
            log.error("Alert cenowy #{} odpalony, ale nie oznaczony w bazie: {}", alert.id(), e.toString());
        }
        String name = marketName(alert);
        Instant detectedLate = !live && Duration.between(candle.closeTime(), now).compareTo(MAX_PRICE_AGE) > 0
                ? candle.openTime()
                : null;
        log.info("Alert cenowy #{} {} odpalony cena {}", alert.id(), name, price);
        publisher.send(PriceAlertMessages.triggered(alert, name, price, now, detectedLate));
    }

    /**
     * Aktywne alerty z bazy, wczytane raz i potem trzymane w pamięci. Gdy baza nie odpowiada —
     * {@code null} i kolejna próba najwcześniej za minutę, żeby strumień (dziesiątki aktualizacji
     * na sekundę) nie pytał bazy przy każdej.
     */
    private Map<Symbol, List<Watched>> loadedOrNull() {
        if (active != null) {
            return active;
        }
        Instant now = clock.instant();
        if (now.isBefore(nextLoadAttempt)) {
            return null;
        }
        try {
            Map<Symbol, List<Watched>> loaded = new HashMap<>();
            for (PriceAlert alert : repository.findActive()) {
                loaded.computeIfAbsent(alert.symbol(), s -> new ArrayList<>()).add(new Watched(alert, null));
            }
            active = loaded;
            log.info("Wczytano {} aktywnych alertow cenowych",
                    loaded.values().stream().mapToInt(List::size).sum());
            return active;
        } catch (RuntimeException e) {
            nextLoadAttempt = now.plus(RELOAD_RETRY);
            log.error("Nie udalo sie wczytac alertow cenowych, ponowie: {}", e.toString());
            return null;
        }
    }
}
