package pl.tradeengine.application.service.pairstop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.model.pairstop.PairStop;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;
import pl.tradeengine.domain.port.NotificationPublisher;
import pl.tradeengine.domain.port.pairstop.PairCloser;
import pl.tradeengine.domain.port.pairstop.PairPositionSource;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Stop loss na parze long + short (np. long ETH, short BTC) na subkoncie Hyperliquid. Bez {@link PairCloser}
 * (etap 0) <b>tylko alert</b>; z nim (etap 1) alert i zamknięcie obu nóg zleceniami, a potem drugi komunikat z
 * tym, co się udało. Plan: {@code docs/pair-stop-loss-plan.md}.
 *
 * <p>Hyperliquid nie ma stopa na dwie nogi, więc stop żyje tutaj: wynik pary to suma
 * {@code szi·(cena − entryPx)} obu nóg, liczona na każdej transakcji ze strumienia świec. Gdy wynik
 * spadnie do poziomu stopu (wynik ≤ poziom), idzie jedna wiadomość „zamknij parę” i stop przestaje
 * być aktywny.
 *
 * <p><b>Skąd co.</b> Ceny: {@link #onLiveUpdate}, ten sam strumień co alerty cenowe. Nogi: odczyt
 * pozycji subkonta co {@code refreshInterval} ({@link #refresh}, osobny wątek) i przy każdej
 * komendzie. Dzięki temu stop liczy się na tym, co faktycznie jest otwarte — także gdy nogi redukuję
 * osobno.
 *
 * <p><b>Jedna para naraz.</b> Przy zakładaniu na subkoncie muszą być dokładnie dwie pozycje, jedna long
 * i jedna short. Druga para z tym samym coinem (ETHBTC i TAOBTC) dałaby jeden wspólny short BTC,
 * którego z giełdy nie da się rozdzielić — stąd ta zasada.
 *
 * <p><b>Ślepy stop nie może milczeć.</b> Brak świeżej ceny nogi albo nieudany odczyt pozycji przez
 * dłuższą chwilę to ostrzeżenie na Telegramie (jedno, i jedno „wróciło”), bo wtedy stop nie jest
 * sprawdzany.
 *
 * <p>Wywoływany z trzech wątków: świec, bota Telegrama i odświeżania — stąd {@code synchronized}.
 * Odczyt pozycji (HTTP) zawsze poza blokadą, żeby nie wstrzymywał wątku świec.
 */
public class PairStopService {

    private static final Logger log = LoggerFactory.getLogger(PairStopService.class);

    private static final MathContext PRICE_CONTEXT = MathContext.DECIMAL64;

    /** Wynik próby założenia albo przesunięcia stopu — każdy ma własną odpowiedź w komendzie. */
    public sealed interface SetResult {
    }

    /** @param closes czy przy stopie aplikacja sama zamknie parę (etap 1), czy tylko przyśle alert */
    public record Created(PairStop stop, List<PairLeg> legs, BigDecimal pnl, boolean closes) implements SetResult {
    }

    public record Moved(PairStop stop, BigDecimal from, BigDecimal pnl, boolean widened) implements SetResult {
    }

    /** Na subkoncie nie ma dokładnie dwóch pozycji. */
    public record NotAPair(List<PairLeg> open) implements SetResult {
    }

    public record SameDirection(List<PairLeg> open) implements SetResult {
    }

    /** Coin spoza zbieranych rynków — nie byłoby dla niego cen. */
    public record UnknownCoin(String coin) implements SetResult {
    }

    public record NoPrice(String coin) implements SetResult {
    }

    /** Poziom na wysokości wyniku albo nad nim — stop zadziałałby od razu. */
    public record WouldTriggerNow(BigDecimal level, BigDecimal pnl) implements SetResult {
    }

    /** Był stop, ale nóg już nie ma — stop zakończony przy okazji komendy. */
    public record PositionsGone(PairStop stop) implements SetResult {
    }

    public sealed interface CancelResult {
    }

    public record Cancelled(PairStop stop, Optional<BigDecimal> pnl) implements CancelResult {
    }

    public record NoStop() implements CancelResult {
    }

    /**
     * Stan do {@code /sl}: stop (albo brak), otwarte pozycje, wynik pary i ratio, jeśli są ceny, oraz
     * wynik według giełdy — do sprawdzenia, czy stop liczy to samo, co widać w interfejsie.
     */
    public record Status(Optional<PairStop> stop, List<PairLeg> open, Optional<BigDecimal> pnl,
                         Optional<BigDecimal> ratio, Optional<BigDecimal> exchangePnl) {
    }

    private record LastPrice(BigDecimal price, Instant observedAt) {
    }

    private final PairStopRepository repository;
    private final PairPositionSource positions;
    private final NotificationPublisher publisher;
    private final Map<String, Market> marketsByCoin = new HashMap<>();
    private final Map<Symbol, Market> marketsBySymbol = new HashMap<>();
    private final Clock clock;
    private final Duration maxPriceAge;
    private final Duration blindAfter;
    private final Duration refreshInterval;
    /** {@code null} = etap 0, tylko alert. */
    private final PairCloser closer;
    /** Zamykanie to kilka zapytań HTTP — nie na wątku świec i nie pod blokadą. */
    private final Executor closeExecutor;

    /** Ostatnia cena każdego coina w jednostkach giełdy (kPEPE za 1000 sztuk). */
    private final Map<String, LastPrice> prices = new HashMap<>();
    private List<PairLeg> legs;
    private Instant legsAt;
    private PairStop active;
    private boolean loaded;

    private boolean priceWarned;
    private boolean readWarned;
    private boolean extraWarned;

    /** Od kiedy serwis czeka na ceny — po starcie strumień potrzebuje chwili, zanim coś przyśle. */
    private final Instant startedAt;

    private ScheduledExecutorService scheduler;

    public PairStopService(PairStopRepository repository, PairPositionSource positions,
                           NotificationPublisher publisher, List<Market> markets, Clock clock,
                           Duration maxPriceAge, Duration blindAfter, Duration refreshInterval) {
        this(repository, positions, publisher, markets, clock, maxPriceAge, blindAfter, refreshInterval, null,
                Runnable::run);
    }

    /**
     * @param closer        zamyka parę po wyzwoleniu; {@code null} = tylko alert (etap 0)
     * @param closeExecutor gdzie zamykać — w aplikacji osobny wątek, w teście {@code Runnable::run}
     */
    public PairStopService(PairStopRepository repository, PairPositionSource positions,
                           NotificationPublisher publisher, List<Market> markets, Clock clock,
                           Duration maxPriceAge, Duration blindAfter, Duration refreshInterval,
                           PairCloser closer, Executor closeExecutor) {
        this.closer = closer;
        this.closeExecutor = closeExecutor;
        this.repository = repository;
        this.positions = positions;
        this.publisher = publisher;
        markets.forEach(market -> {
            marketsByCoin.put(market.coin(), market);
            marketsBySymbol.put(market.symbol(), market);
        });
        this.clock = clock;
        this.maxPriceAge = maxPriceAge;
        this.blindAfter = blindAfter;
        this.refreshInterval = refreshInterval;
        this.startedAt = clock.instant();
    }

    // --- cykl życia --------------------------------------------------------------------------------

    /** Wczytuje aktywny stop i uruchamia odświeżanie pozycji na własnym wątku. */
    public synchronized void start() {
        loadActive();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "pair-stop");
            thread.setDaemon(true);
            return thread;
        });
        long periodMs = refreshInterval.toMillis();
        scheduler.scheduleWithFixedDelay(this::refreshSafely, 0, periodMs, TimeUnit.MILLISECONDS);
        log.info("SL na parze wlaczony ({}), odswiezanie pozycji co {}",
                closer == null ? "tylko alert" : "ZAMYKA PARE", refreshInterval);
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    private void refreshSafely() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.error("Odswiezanie SL na parze nie powiodlo sie: {}", e.toString(), e);
        }
    }

    // --- ceny --------------------------------------------------------------------------------------

    /** Aktualizacja trwającej M5 ze strumienia — w praktyce każda transakcja. */
    public synchronized void onLiveUpdate(Candle update) {
        if (update.timeframe() != Timeframe.M5) {
            return;
        }
        Market market = marketsBySymbol.get(update.symbol());
        if (market == null) {
            return;
        }
        // Świece są przeliczone na sztukę; pozycje giełdy są w jej jednostkach (kPEPE = 1000 sztuk).
        BigDecimal exchangePrice = update.close().divide(market.priceMultiplier(), PRICE_CONTEXT);
        prices.put(market.coin(), new LastPrice(exchangePrice, clock.instant()));
        if (active != null && active.covers(market.coin())) {
            check();
        }
    }

    // --- odświeżanie -------------------------------------------------------------------------------

    /** Odczyt pozycji subkonta i pilnowanie, czy stop nie jest ślepy. Co {@code refreshInterval}. */
    public void refresh() {
        List<PairLeg> fresh;
        try {
            fresh = positions.positions();
        } catch (RuntimeException e) {
            log.warn("Nie udalo sie odczytac pozycji subkonta: {}", e.toString());
            readFailed();
            return;
        }
        applyRefresh(fresh);
    }

    private synchronized void readFailed() {
        if (!ensureLoaded() || active == null || readWarned) {
            return;
        }
        Instant now = clock.instant();
        if (legsAt == null || Duration.between(legsAt, now).compareTo(blindAfter) > 0) {
            readWarned = true;
            publisher.send(PairStopMessages.readBlind(active, blindAfter));
        }
    }

    private synchronized void applyRefresh(List<PairLeg> fresh) {
        updateLegs(fresh);
        if (readWarned) {
            readWarned = false;
            publisher.send(PairStopMessages.readBack());
        }
        if (!ensureLoaded() || active == null) {
            return;
        }
        if (openLegsOf(active).isEmpty()) {
            end(active);
            return;
        }
        warnAboutOtherPositions();
        watchPrices();
        check();
    }

    private void warnAboutOtherPositions() {
        List<PairLeg> others = legs.stream()
                .filter(PairLeg::isOpen)
                .filter(leg -> !active.covers(leg.coin()))
                .toList();
        if (others.isEmpty()) {
            extraWarned = false;
        } else if (!extraWarned) {
            extraWarned = true;
            publisher.send(PairStopMessages.otherPositions(active, others));
        }
    }

    private void watchPrices() {
        Instant now = clock.instant();
        Optional<String> stale = openLegsOf(active).stream()
                .map(PairLeg::coin)
                .filter(coin -> blindFor(coin, now).compareTo(maxPriceAge) > 0)
                .findFirst();
        if (stale.isPresent() && !priceWarned) {
            priceWarned = true;
            publisher.send(PairStopMessages.priceBlind(active, stale.get(), maxPriceAge));
        } else if (stale.isEmpty() && priceWarned) {
            priceWarned = false;
            publisher.send(PairStopMessages.priceBack(active));
        }
    }

    // --- komendy -----------------------------------------------------------------------------------

    /**
     * {@code /sl <poziom>}: bez stopu zakłada go na tym poziomie, ze stopem — przesuwa. Odczyt pozycji
     * może rzucić wyjątek; wtedy nic się nie zmienia.
     */
    public SetResult set(BigDecimal level) {
        List<PairLeg> fresh = positions.positions();
        return applySet(fresh, level);
    }

    private synchronized SetResult applySet(List<PairLeg> fresh, BigDecimal level) {
        requireLoaded();
        updateLegs(fresh);
        Instant now = clock.instant();
        if (active == null) {
            return create(level, now);
        }
        List<PairLeg> open = openLegsOf(active);
        if (open.isEmpty()) {
            PairStop ended = active;
            end(active);
            return new PositionsGone(ended);
        }
        Optional<String> missing = coinWithoutPrice(open, now);
        if (missing.isPresent()) {
            return new NoPrice(missing.get());
        }
        BigDecimal pnl = pnl(open, now);
        if (level.compareTo(pnl) >= 0) {
            return new WouldTriggerNow(level, pnl);
        }
        BigDecimal from = active.level();
        repository.changeLevel(active.id(), from, level, pnl, now);
        active = active.withLevel(level);
        log.info("SL pary {}/{} przesuniety {} -> {} (wynik {})", active.longCoin(), active.shortCoin(), from, level, pnl);
        return new Moved(active, from, pnl, level.compareTo(from) < 0);
    }

    private SetResult create(BigDecimal level, Instant now) {
        List<PairLeg> open = legs.stream().filter(PairLeg::isOpen).toList();
        if (open.size() != 2) {
            return new NotAPair(open);
        }
        if (open.get(0).isLong() == open.get(1).isLong()) {
            return new SameDirection(open);
        }
        for (PairLeg leg : open) {
            if (!marketsByCoin.containsKey(leg.coin())) {
                return new UnknownCoin(leg.coin());
            }
        }
        Optional<String> missing = coinWithoutPrice(open, now);
        if (missing.isPresent()) {
            return new NoPrice(missing.get());
        }
        BigDecimal pnl = pnl(open, now);
        if (level.compareTo(pnl) >= 0) {
            return new WouldTriggerNow(level, pnl);
        }
        PairLeg longLeg = open.get(0).isLong() ? open.get(0) : open.get(1);
        PairLeg shortLeg = open.get(0).isLong() ? open.get(1) : open.get(0);
        active = repository.create(level, longLeg.coin(), shortLeg.coin(), pnl, now);
        priceWarned = false;
        extraWarned = false;
        log.info("SL pary {}/{} zalozony na {} (wynik {})", longLeg.coin(), shortLeg.coin(), level, pnl);
        return new Created(active, List.of(longLeg, shortLeg), pnl, closer != null);
    }

    /** {@code /sl off} i przycisk ❌. Pod tą samą blokadą co sprawdzanie — albo odpali, albo zostanie usunięty. */
    public synchronized CancelResult cancel() {
        requireLoaded();
        if (active == null) {
            return new NoStop();
        }
        PairStop cancelled = active;
        Optional<BigDecimal> pnl = currentPnl(cancelled, clock.instant());
        active = null;
        repository.close(cancelled.id(), PairStopStatus.CANCELLED, clock.instant(), pnl.orElse(null));
        log.info("SL pary {}/{} usuniety", cancelled.longCoin(), cancelled.shortCoin());
        return new Cancelled(cancelled, pnl);
    }

    /** {@code /sl} bez liczby. Odczyt pozycji może rzucić wyjątek. */
    public Status status() {
        List<PairLeg> fresh = positions.positions();
        return applyStatus(fresh);
    }

    private synchronized Status applyStatus(List<PairLeg> fresh) {
        requireLoaded();
        updateLegs(fresh);
        Instant now = clock.instant();
        if (active != null && openLegsOf(active).isEmpty()) {
            end(active);
        }
        List<PairLeg> open = active != null
                ? openLegsOf(active)
                : legs.stream().filter(PairLeg::isOpen).toList();
        Optional<BigDecimal> pnl = open.isEmpty() || coinWithoutPrice(open, now).isPresent()
                ? Optional.empty()
                : Optional.of(pnl(open, now));
        Optional<BigDecimal> exchangePnl = open.isEmpty() || open.stream().anyMatch(leg -> leg.exchangePnl() == null)
                ? Optional.empty()
                : Optional.of(open.stream().map(PairLeg::exchangePnl).reduce(BigDecimal.ZERO, BigDecimal::add));
        return new Status(Optional.ofNullable(active), open, pnl, ratio(open, now), exchangePnl);
    }

    // --- sprawdzanie -------------------------------------------------------------------------------

    private void check() {
        if (active == null || legs == null) {
            return;
        }
        Instant now = clock.instant();
        List<PairLeg> open = openLegsOf(active);
        if (open.isEmpty() || coinWithoutPrice(open, now).isPresent()) {
            return;
        }
        BigDecimal pnl = pnl(open, now);
        if (pnl.compareTo(active.level()) <= 0) {
            trigger(open, pnl, now);
        }
    }

    /**
     * Najpierw zdjęcie z pamięci i wiadomość, potem zapis: nieudany zapis nie może zatrzymać alertu.
     * Po restarcie taki stop wróci jako aktywny i może przyjść drugi raz — nadmiarowy alert jest
     * lepszy niż przegapiony.
     */
    private void trigger(List<PairLeg> open, BigDecimal pnl, Instant now) {
        PairStop fired = active;
        active = null;
        log.warn("SL pary {}/{} WYZWOLONY: wynik {} <= {}", fired.longCoin(), fired.shortCoin(), pnl, fired.level());
        publisher.send(closer == null ? PairStopMessages.triggered(fired, open, pnl)
                : PairStopMessages.triggeredClosing(fired, open, pnl));
        try {
            repository.close(fired.id(), PairStopStatus.TRIGGERED, now, pnl);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie zapisac wyzwolenia SL pary #{}: {}", fired.id(), e.toString(), e);
        }
        if (closer != null) {
            List<PairLeg> toClose = List.copyOf(open);
            try {
                closeExecutor.execute(() -> closeAndReport(fired, toClose));
            } catch (RuntimeException e) {
                // Np. executor zamknięty przy wyłączaniu aplikacji — alert już poszedł, więc mówimy, że nic nie zamknięto.
                log.error("Nie udalo sie uruchomic zamykania pary: {}", e.toString(), e);
                publisher.send(PairStopMessages.closeFailed(fired, toClose, e.toString()));
            }
        }
    }

    /**
     * Poza blokadą: zamykanie trwa (zapytania do giełdy), a w tym czasie ceny i komendy muszą działać. Stop jest już
     * zdjęty, więc drugi raz nie wystrzeli. Każde zakończenie kończy się wiadomością — także wyjątek.
     */
    private void closeAndReport(PairStop fired, List<PairLeg> open) {
        PairCloseResult result;
        try {
            result = closer.close(open);
        } catch (RuntimeException e) {
            log.error("Zamykanie pary {}/{} nie powiodlo sie: {}", fired.longCoin(), fired.shortCoin(), e.toString(), e);
            publisher.send(PairStopMessages.closeFailed(fired, open, e.getMessage()));
            return;
        }
        log.info("Zamykanie pary {}/{}: {}", fired.longCoin(), fired.shortCoin(), result);
        publisher.send(PairStopMessages.closed(fired, result));
    }

    private void end(PairStop stop) {
        active = null;
        log.info("SL pary {}/{} zakonczony — pozycje zamkniete", stop.longCoin(), stop.shortCoin());
        publisher.send(PairStopMessages.ended(stop));
        try {
            repository.close(stop.id(), PairStopStatus.ENDED, clock.instant(), null);
        } catch (RuntimeException e) {
            log.error("Nie udalo sie zapisac konca SL pary #{}: {}", stop.id(), e.toString(), e);
        }
    }

    // --- pomocnicze --------------------------------------------------------------------------------

    private void updateLegs(List<PairLeg> fresh) {
        legs = List.copyOf(fresh);
        legsAt = clock.instant();
    }

    private List<PairLeg> openLegsOf(PairStop stop) {
        if (legs == null) {
            return List.of();
        }
        return legs.stream().filter(PairLeg::isOpen).filter(leg -> stop.covers(leg.coin())).toList();
    }

    private Optional<BigDecimal> currentPnl(PairStop stop, Instant now) {
        List<PairLeg> open = openLegsOf(stop);
        if (open.isEmpty() || coinWithoutPrice(open, now).isPresent()) {
            return Optional.empty();
        }
        return Optional.of(pnl(open, now));
    }

    private BigDecimal pnl(List<PairLeg> open, Instant now) {
        return open.stream()
                .map(leg -> leg.pnlAt(freshPrice(leg.coin(), now).orElseThrow()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Kurs long/short za sztukę (np. ETH/BTC), gdy otwarte są dokładnie dwie nogi w przeciwne strony. */
    private Optional<BigDecimal> ratio(List<PairLeg> open, Instant now) {
        if (open.size() != 2 || open.get(0).isLong() == open.get(1).isLong()) {
            return Optional.empty();
        }
        PairLeg longLeg = open.get(0).isLong() ? open.get(0) : open.get(1);
        PairLeg shortLeg = open.get(0).isLong() ? open.get(1) : open.get(0);
        Optional<BigDecimal> longPrice = perToken(longLeg.coin(), now);
        Optional<BigDecimal> shortPrice = perToken(shortLeg.coin(), now);
        if (longPrice.isEmpty() || shortPrice.isEmpty() || shortPrice.get().signum() == 0) {
            return Optional.empty();
        }
        return Optional.of(longPrice.get().divide(shortPrice.get(), PRICE_CONTEXT));
    }

    private Optional<BigDecimal> perToken(String coin, Instant now) {
        Market market = marketsByCoin.get(coin);
        return market == null ? Optional.empty()
                : freshPrice(coin, now).map(price -> price.multiply(market.priceMultiplier()));
    }

    /**
     * Jak długo nie ma ceny coina. Bez żadnej ceny liczy się od startu — inaczej każdy restart, w którym
     * pierwsze odświeżenie wyprzedza strumień, kończyłby się fałszywym ostrzeżeniem.
     */
    private Duration blindFor(String coin, Instant now) {
        LastPrice last = prices.get(coin);
        return Duration.between(last == null ? startedAt : last.observedAt(), now);
    }

    private Optional<String> coinWithoutPrice(List<PairLeg> open, Instant now) {
        return open.stream().map(PairLeg::coin).filter(coin -> freshPrice(coin, now).isEmpty()).findFirst();
    }

    private Optional<BigDecimal> freshPrice(String coin, Instant now) {
        LastPrice last = prices.get(coin);
        if (last == null || Duration.between(last.observedAt(), now).compareTo(maxPriceAge) > 0) {
            return Optional.empty();
        }
        return Optional.of(last.price());
    }

    private void requireLoaded() {
        if (!ensureLoaded()) {
            throw new IllegalStateException("Nie udalo sie wczytac aktywnego SL pary");
        }
    }

    private boolean ensureLoaded() {
        if (!loaded) {
            loadActive();
        }
        return loaded;
    }

    private void loadActive() {
        try {
            active = repository.findActive().orElse(null);
            loaded = true;
            if (active != null) {
                log.info("Wczytany aktywny SL pary {}/{} na {}", active.longCoin(), active.shortCoin(), active.level());
            }
        } catch (RuntimeException e) {
            log.error("Nie udalo sie wczytac aktywnego SL pary: {}", e.toString(), e);
        }
    }
}
