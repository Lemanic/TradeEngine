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
import java.math.MathContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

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
 * <p><b>Ratio dwóch rynków</b> ({@code tao/btc}) liczy się z ostatnich cen obu nóg, przy każdej
 * aktualizacji którejkolwiek. High/low świec są tu bezużyteczne — szczyt A/B to nie szczyt A przez
 * szczyt B, bo nie padły w tej samej chwili. Dlatego:
 * <ul>
 *     <li>na żywo liczy się tylko para cen z jednej chwili: obie nie starsze niż
 *     {@link #MAX_RATIO_LEG_AGE}. Cicha noga niczego nie gubi — jej następna transakcja sama
 *     uruchamia sprawdzenie, już z dwiema świeżymi cenami;</li>
 *     <li>po przerwie albo restarcie — zamknięcia M5 obu nóg z <em>tej samej</em> świecy. Rynki
 *     dociągają historię po kolei, więc zamknięcia pierwszego czekają na drugi ({@link #closes}).
 *     Knot ratio z czasu przerwy, który nie przetrwał do zamknięcia M5, jest nie do odtworzenia.</li>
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
    /** Najstarsza noga, z której ratio może odpalić alert. */
    static final Duration MAX_RATIO_LEG_AGE = Duration.ofMinutes(1);
    /**
     * Najstarsza noga przy zakładaniu alertu i na liście: tu ratio tylko ustala kierunek, a TAO miewa
     * do 4 minut bez transakcji (zmierzone 17–20.12.2026) — z limitem minuty co dziesiąta komenda
     * kończyłaby się „brak świeżej ceny”.
     */
    static final Duration MAX_RATIO_LEG_AGE_TO_CREATE = Duration.ofMinutes(5);
    /** Tyle zamknięć M5 nogi czeka na drugą: 17 dni, czyli cała historia M5, jaką oddaje Hyperliquid. */
    private static final int MAX_CLOSES = 5000;
    private static final Duration RELOAD_RETRY = Duration.ofMinutes(1);

    /** Wynik próby utworzenia alertu — każdy przypadek ma własną odpowiedź w komendzie. */
    public sealed interface CreateResult {
    }

    public record Created(PriceAlert alert, String marketName, Duration priceAge) implements CreateResult {
    }

    public record UnknownMarket(String input, Set<String> known) implements CreateResult {
    }

    /** Ratio rynku do samego siebie. */
    public record SameMarket(String marketName) implements CreateResult {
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

    /**
     * Aktywne alerty: na cenę po rynku, na ratio osobno — te dotyczą dwóch rynków naraz i nie mają
     * świecy odniesienia.
     */
    private static final class ActiveAlerts {

        private final Map<Symbol, List<Watched>> byMarket = new HashMap<>();
        private final List<PriceAlert> ratios = new ArrayList<>();

        void add(PriceAlert alert, Candle baseline) {
            if (alert.isRatio()) {
                ratios.add(alert);
            } else {
                byMarket.computeIfAbsent(alert.symbol(), s -> new ArrayList<>()).add(new Watched(alert, baseline));
            }
        }

        Stream<PriceAlert> all() {
            return Stream.concat(byMarket.values().stream().flatMap(List::stream).map(Watched::alert), ratios.stream());
        }

        void remove(PriceAlert alert) {
            ratios.remove(alert);
            byMarket.getOrDefault(alert.symbol(), new ArrayList<>()).removeIf(watched -> watched.alert().equals(alert));
        }

        /** Kopia: odpalenie usuwa alert z listy w trakcie przeglądania. */
        List<PriceAlert> ratiosOf(Symbol market) {
            return ratios.stream().filter(alert -> alert.involves(market)).toList();
        }
    }

    private final PriceAlertRepository repository;
    private final NotificationPublisher publisher;
    private final MarketNames names;
    private final Map<Symbol, Market> markets = new HashMap<>();
    private final Clock clock;

    private final Map<Symbol, LastPrice> lastPrices = new HashMap<>();
    private final Map<Symbol, Candle> liveCandles = new HashMap<>();
    /** Zamknięcia M5 nóg aktywnych ratio, po otwarciu świecy — patrz opis klasy. */
    private final Map<Symbol, NavigableMap<Instant, BigDecimal>> closes = new HashMap<>();
    private ActiveAlerts active;
    private Instant nextLoadAttempt = Instant.MIN;

    public PriceAlertService(PriceAlertRepository repository, NotificationPublisher publisher, List<Market> markets,
                             Clock clock) {
        this.repository = repository;
        this.publisher = publisher;
        this.names = new MarketNames(markets);
        markets.forEach(market -> this.markets.put(market.symbol(), market));
        this.clock = clock;
    }

    /** @param marketInput rynek ({@code btc}) albo dwa rynki rozdzielone ukośnikiem ({@code tao/btc}) */
    public synchronized CreateResult create(String marketInput, BigDecimal target, String note) {
        return marketInput.contains("/")
                ? createRatio(marketInput, target, note)
                : createPrice(marketInput, target, note);
    }

    private CreateResult createRatio(String input, BigDecimal target, String note) {
        String[] sides = input.split("/", -1);
        if (sides.length != 2 || sides[0].isBlank() || sides[1].isBlank()) {
            return new UnknownMarket(input, names.displayNames());
        }
        for (String side : sides) {
            if (names.resolve(side).isEmpty()) {
                return new UnknownMarket(side, names.displayNames());
            }
        }
        Symbol base = names.resolve(sides[0]).orElseThrow().symbol();
        Symbol quote = names.resolve(sides[1]).orElseThrow().symbol();
        if (base.equals(quote)) {
            return new SameMarket(marketName(base));
        }
        Instant now = clock.instant();
        for (Symbol leg : List.of(base, quote)) {
            if (freshPrice(leg, now, MAX_RATIO_LEG_AGE_TO_CREATE).isEmpty()) {
                return new NoPrice(marketName(leg));
            }
        }
        BigDecimal ratio = ratio(base, quote, now, MAX_RATIO_LEG_AGE_TO_CREATE).orElseThrow();
        String name = marketName(base) + "/" + marketName(quote);
        Optional<CreateResult> refused = refusal(name, target, ratio, PriceAlertMessages.roundRatio(ratio));
        if (refused.isPresent()) {
            return refused.get();
        }
        ActiveAlerts alerts = loaded();

        PriceAlert alert = repository.create(base, quote, target,
                PriceAlertDirection.of(target, ratio).orElseThrow(), note, ratio, now);
        alerts.add(alert, null);
        log.info("Alert na ratio #{} {} {} {} (teraz {})", alert.id(), name, alert.direction(), target, ratio);
        Instant older = Stream.of(base, quote).map(leg -> lastPrices.get(leg).observedAt())
                .min(Comparator.naturalOrder()).orElseThrow();
        return new Created(alert, name, Duration.between(older, now));
    }

    /** Powód, dla którego poziom nie nadaje się na alert przy tej cenie (albo ratio). */
    private static Optional<CreateResult> refusal(String name, BigDecimal target, BigDecimal price, BigDecimal shown) {
        if (target.compareTo(price) == 0) {
            return Optional.of(new AlreadyThere(name, shown));
        }
        if (target.compareTo(price.multiply(IMPLAUSIBLE_FACTOR)) > 0
                || target.multiply(IMPLAUSIBLE_FACTOR).compareTo(price) < 0) {
            return Optional.of(new Implausible(name, target, shown));
        }
        return Optional.empty();
    }

    private CreateResult createPrice(String marketInput, BigDecimal target, String note) {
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
        Optional<CreateResult> refused = refusal(name, target, price, price);
        if (refused.isPresent()) {
            return refused.get();
        }
        ActiveAlerts alerts = loaded();

        PriceAlert alert = repository.create(market.symbol(), null, target,
                PriceAlertDirection.of(target, price).orElseThrow(), note, price, now);
        Candle live = liveCandles.get(market.symbol());
        Candle baseline = live != null && live.openTime().equals(CandleBuckets.bucketStart(Timeframe.M5, now))
                ? live
                : null;
        alerts.add(alert, baseline);
        log.info("Alert cenowy #{} {} {} {} (cena {})", alert.id(), name, alert.direction(), target, price);
        return new Created(alert, name, Duration.between(last.observedAt(), now));
    }

    /** Aktywne alerty w kolejności numerów, z bieżącą ceną, jeśli jest świeża. */
    public synchronized List<ActiveAlert> active() {
        ActiveAlerts alerts = loaded();
        Instant now = clock.instant();
        return alerts.all()
                .sorted(Comparator.comparingLong(PriceAlert::id))
                .map(alert -> new ActiveAlert(alert, marketName(alert), currentPrice(alert, now)))
                .toList();
    }

    private Optional<BigDecimal> currentPrice(PriceAlert alert, Instant now) {
        return alert.isRatio()
                ? ratio(alert.symbol(), alert.quote(), now, MAX_RATIO_LEG_AGE_TO_CREATE)
                : freshPrice(alert.symbol(), now, MAX_PRICE_AGE);
    }

    /**
     * Anuluje alert. Aktywny znika z obserwacji od razu — pod tą samą blokadą co sprawdzanie cen,
     * więc alert albo odpali, albo zostanie anulowany, nigdy jedno i drugie. Numer nieaktywny
     * dostaje odpowiedź, co się z nim stało.
     */
    public synchronized CancelResult cancel(long id) {
        ActiveAlerts alerts = loaded();
        Instant now = clock.instant();
        Optional<PriceAlert> watched = alerts.all().filter(alert -> alert.id() == id).findFirst();
        if (watched.isPresent()) {
            repository.markCancelled(id, now);
            alerts.remove(watched.get());
            log.info("Alert cenowy #{} anulowany", id);
            return new Cancelled(watched.get(), marketName(watched.get()));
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

    private Optional<BigDecimal> freshPrice(Symbol symbol, Instant now, Duration maxAge) {
        LastPrice last = lastPrices.get(symbol);
        if (last == null || Duration.between(last.observedAt(), now).compareTo(maxAge) > 0) {
            return Optional.empty();
        }
        return Optional.of(last.price());
    }

    /** Ratio z ostatnich cen, puste, gdy którejś nogi nie ma albo jest starsza niż {@code maxLegAge}. */
    private Optional<BigDecimal> ratio(Symbol base, Symbol quote, Instant now, Duration maxLegAge) {
        return freshPrice(base, now, maxLegAge).flatMap(basePrice ->
                freshPrice(quote, now, maxLegAge).map(quotePrice -> divide(basePrice, quotePrice)));
    }

    private static BigDecimal divide(BigDecimal base, BigDecimal quote) {
        return base.divide(quote, MathContext.DECIMAL64);
    }

    private String marketName(PriceAlert alert) {
        return alert.isRatio()
                ? marketName(alert.symbol()) + "/" + marketName(alert.quote())
                : marketName(alert.symbol());
    }

    private String marketName(Symbol symbol) {
        Market market = markets.get(symbol);
        return market != null ? MarketNames.shortName(market) : symbol.code();
    }

    /** Aktualizacja trwającej M5 ze strumienia. */
    public synchronized void onLiveUpdate(Candle update) {
        if (update.timeframe() != Timeframe.M5) {
            return;
        }
        liveCandles.put(update.symbol(), update);
        // Świeca sprzed zerwania, odesłana po powrocie strumienia, nie jest świeżą ceną: najpóźniej
        // z chwili swojego zamknięcia. Dla ratio to różnica między parą cen z jednej chwili a zlepkiem.
        Instant now = clock.instant();
        Instant observedAt = update.closeTime().isBefore(now) ? update.closeTime() : now;
        lastPrices.put(update.symbol(), new LastPrice(update.close(), observedAt));
        check(update, true);
        checkRatiosLive(update, now);
    }

    private void checkRatiosLive(Candle update, Instant now) {
        ActiveAlerts alerts = loadedOrNull();
        if (alerts == null) {
            return;
        }
        for (PriceAlert alert : alerts.ratiosOf(update.symbol())) {
            ratio(alert.symbol(), alert.quote(), now, MAX_RATIO_LEG_AGE)
                    .ifPresent(ratio -> fireIfReached(alerts, alert, ratio, update, true));
        }
    }

    private void fireIfReached(ActiveAlerts alerts, PriceAlert alert, BigDecimal ratio, Candle candle, boolean live) {
        if (alert.direction().reachedBy(ratio, alert.target())) {
            alerts.remove(alert);
            fire(alert, ratio, candle, live);
        }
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
        checkRatiosClosed(candle);
    }

    /**
     * Zamknięcie jednej nogi: zapamiętane, a gdy druga ma już zamknięcie tej samej świecy — ratio z
     * obu. Świeca zamknięta przed utworzeniem alertu się nie liczy; trwająca w chwili utworzenia tak,
     * bo jej zamknięcie padło później.
     */
    private void checkRatiosClosed(Candle candle) {
        ActiveAlerts alerts = loadedOrNull();
        if (alerts == null) {
            return;
        }
        List<PriceAlert> ratios = alerts.ratiosOf(candle.symbol());
        if (ratios.isEmpty()) {
            closes.remove(candle.symbol());
            return;
        }
        NavigableMap<Instant, BigDecimal> own = closes.computeIfAbsent(candle.symbol(), s -> new TreeMap<>());
        own.put(candle.openTime(), candle.close());
        if (own.size() > MAX_CLOSES) {
            own.pollFirstEntry();
        }
        for (PriceAlert alert : ratios) {
            BigDecimal base = closeAt(alert.symbol(), candle.openTime());
            BigDecimal quote = closeAt(alert.quote(), candle.openTime());
            if (base != null && quote != null && candle.closeTime().isAfter(alert.createdAt())) {
                fireIfReached(alerts, alert, divide(base, quote), candle, false);
            }
        }
    }

    private BigDecimal closeAt(Symbol symbol, Instant openTime) {
        NavigableMap<Instant, BigDecimal> own = closes.get(symbol);
        return own == null ? null : own.get(openTime);
    }

    private void check(Candle candle, boolean live) {
        ActiveAlerts alerts = loadedOrNull();
        if (alerts == null) {
            return;
        }
        List<Watched> watched = alerts.byMarket.get(candle.symbol());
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

    /** Aktywne alerty na potrzeby komendy — ta, inaczej niż strumień, ma odpowiedzieć błędem. */
    private ActiveAlerts loaded() {
        ActiveAlerts alerts = loadedOrNull();
        if (alerts == null) {
            throw new IllegalStateException("Nie udalo sie wczytac aktywnych alertow cenowych");
        }
        return alerts;
    }

    /**
     * Aktywne alerty z bazy, wczytane raz i potem trzymane w pamięci. Gdy baza nie odpowiada —
     * {@code null} i kolejna próba najwcześniej za minutę, żeby strumień (dziesiątki aktualizacji
     * na sekundę) nie pytał bazy przy każdej.
     */
    private ActiveAlerts loadedOrNull() {
        if (active != null) {
            return active;
        }
        Instant now = clock.instant();
        if (now.isBefore(nextLoadAttempt)) {
            return null;
        }
        try {
            ActiveAlerts loaded = new ActiveAlerts();
            repository.findActive().forEach(alert -> loaded.add(alert, null));
            active = loaded;
            log.info("Wczytano {} aktywnych alertow cenowych", loaded.all().count());
            return active;
        } catch (RuntimeException e) {
            nextLoadAttempt = now.plus(RELOAD_RETRY);
            log.error("Nie udalo sie wczytac alertow cenowych, ponowie: {}", e.toString());
            return null;
        }
    }
}
