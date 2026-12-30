package pl.tradeengine.application.service.portfolio;

import pl.tradeengine.application.service.candle.LiveCandles;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.portfolio.HistoryRange;
import pl.tradeengine.domain.port.candle.CandleRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Ceny rynkowe dla zakładki „Rynek” dashboardu: cena, wykres, ATH i ostatni dołek — z kontraktów
 * Hyperliquid zbieranych przez {@code CandleCollectionService}, w USD.
 *
 * <p>Nic tu nie jest zapisywane: ATH i dołek liczą się przy każdym zapytaniu z dziennych świec w
 * bazie, świec M5 od ostatniej zamkniętej doby i trwającej świecy ze strumienia. Nowy dołek albo
 * nowe ATH widać więc od razu, bez zamknięcia dnia i bez niczyjej ręki.
 *
 * <p>Dołek to najniższa cena <em>po</em> ATH — dno ostatniej bessy. Liczy się od świecy następnej
 * po świecy szczytu, bo w obrębie jednej świecy dziennej nie wiadomo, czy low był przed szczytem,
 * czy po nim.
 */
public class MarketPriceService {

    /** Cena ze strumienia starsza niż to nie jest „na żywo” — strumień mógł się zerwać. */
    static final Duration LIVE_MAX_AGE = Duration.ofMinutes(2);

    /** Bez żadnej świecy dziennej ekstrema liczą się z tylu dni M5 (tyle ich trzyma retencja). */
    static final Duration TAIL_WITHOUT_DAILY = Duration.ofDays(30);

    /**
     * Aktywo pokazywane na zakładce.
     *
     * @param athSeed ATH sprzed historii świec — Hyperliquid notuje rynek dopiero od jego wejścia
     *                na giełdę, więc wcześniejszy szczyt (TAO, kwiecień 2024) trzeba podać. Liczy się
     *                tylko, dopóki świece nie pokażą wyższego.
     */
    public record Definition(String asset, String name, Symbol symbol, Optional<Extreme> athSeed) {
        public Definition {
            Objects.requireNonNull(asset, "asset");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(athSeed, "athSeed");
        }
    }

    /** Skrajna cena i moment otwarcia świecy, w której padła. */
    public record Extreme(BigDecimal value, Instant at) {
    }

    public record Point(Instant t, BigDecimal value) {
    }

    public record Change(BigDecimal abs, BigDecimal pct) {
    }

    /**
     * @param change   od pierwszego punktu wykresu do ceny; {@code null}, gdy wykres ma tylko cenę
     * @param lowToAth pozycja ceny między dołkiem (0) a ATH (100); {@code null}, gdy ATH = dołek
     */
    public record AssetOverview(String asset, String name, BigDecimal price, Instant priceAt, boolean live,
                                Change change, Extreme ath, Extreme low, BigDecimal fromAth, BigDecimal fromLow,
                                BigDecimal lowToAth, List<Point> points) {
    }

    public record Overview(HistoryRange range, String interval, List<AssetOverview> assets) {
    }

    /** Rozdzielczość wykresu dla zakresu; {@code weekly} próbkuje dzienne świece po tygodniu. */
    record Resolution(Timeframe timeframe, String code, boolean weekly) {
        static Resolution of(HistoryRange range) {
            return switch (range) {
                case H24 -> new Resolution(Timeframe.M15, "15m", false);
                case D7 -> new Resolution(Timeframe.H1, "1h", false);
                case D30 -> new Resolution(Timeframe.H4, "4h", false);
                case D90, Y1 -> new Resolution(Timeframe.D1, "1d", false);
                case ALL -> new Resolution(Timeframe.D1, "1w", true);
            };
        }
    }

    private record Price(BigDecimal value, Instant at, boolean live) {
    }

    private final List<Definition> definitions;
    private final CandleRepository candles;
    private final LiveCandles liveCandles;
    private final Clock clock;

    public MarketPriceService(List<Definition> definitions, CandleRepository candles, LiveCandles liveCandles,
                              Clock clock) {
        this.definitions = List.copyOf(definitions);
        this.candles = candles;
        this.liveCandles = liveCandles;
        this.clock = clock;
    }

    /** Aktywa w kolejności konfiguracji; aktywo bez żadnej świecy jest pominięte. */
    public Overview overview(HistoryRange range) {
        Instant now = clock.instant();
        Resolution resolution = Resolution.of(range);
        List<AssetOverview> assets = new ArrayList<>();
        for (Definition definition : definitions) {
            overview(definition, range, resolution, now).ifPresent(assets::add);
        }
        return new Overview(range, resolution.code(), assets);
    }

    private Optional<AssetOverview> overview(Definition definition, HistoryRange range, Resolution resolution,
                                             Instant now) {
        Symbol symbol = definition.symbol();
        List<Candle> daily = candles.findFrom(symbol, Timeframe.D1, Instant.EPOCH);
        Instant tailFrom = daily.isEmpty() ? now.minus(TAIL_WITHOUT_DAILY) : last(daily).closeTime();
        List<Candle> tail = candles.findFrom(symbol, Timeframe.M5, tailFrom);
        Instant storedUntil = tail.isEmpty() ? tailFrom : last(tail).closeTime();

        List<Candle> history = new ArrayList<>(daily);
        history.addAll(tail);
        Optional<LiveCandles.Live> live = liveCandles.latest(symbol)
                .filter(l -> !l.candle().openTime().isBefore(storedUntil));
        live.ifPresent(l -> history.add(l.candle()));
        if (history.isEmpty()) {
            return Optional.empty();
        }

        Price price = price(daily, tail, live, now);
        Extreme ath = ath(history, definition.athSeed(), price);
        Extreme low = lowAfter(history, ath, price);

        List<Point> points = points(symbol, range, resolution, daily, price, now);
        Change change = change(points, price);

        BigDecimal lowToAth = ath.value().compareTo(low.value()) == 0
                ? null
                : clamp(PortfolioMetrics.pct(price.value().subtract(low.value()), ath.value().subtract(low.value())));

        return Optional.of(new AssetOverview(definition.asset(), definition.name(),
                PortfolioMetrics.price(price.value()), price.at(), price.live(), change,
                new Extreme(PortfolioMetrics.price(ath.value()), ath.at()),
                new Extreme(PortfolioMetrics.price(low.value()), low.at()),
                PortfolioMetrics.pct(price.value().subtract(ath.value()), ath.value()),
                PortfolioMetrics.pct(price.value().subtract(low.value()), low.value()),
                lowToAth, points));
    }

    /** Najświeższa znana cena: ze strumienia, jeśli jest nowsza od zapisanych świec. */
    private static Price price(List<Candle> daily, List<Candle> tail, Optional<LiveCandles.Live> live, Instant now) {
        Candle stored = null;
        for (List<Candle> series : List.of(daily, tail)) {
            if (!series.isEmpty() && (stored == null || last(series).closeTime().isAfter(stored.closeTime()))) {
                stored = last(series);
            }
        }
        if (live.isPresent() && (stored == null || live.get().observedAt().isAfter(stored.closeTime()))) {
            LiveCandles.Live l = live.get();
            boolean fresh = !l.observedAt().isBefore(now.minus(LIVE_MAX_AGE));
            return new Price(l.candle().close(), l.observedAt(), fresh);
        }
        return new Price(stored.close(), stored.closeTime(), false);
    }

    private static Extreme ath(List<Candle> history, Optional<Extreme> seed, Price price) {
        Extreme ath = null;
        for (Candle candle : history) {
            if (ath == null || candle.high().compareTo(ath.value()) > 0) {
                ath = new Extreme(candle.high(), candle.openTime());
            }
        }
        if (seed.isPresent() && seed.get().value().compareTo(ath.value()) > 0) {
            ath = seed.get();
        }
        if (price.value().compareTo(ath.value()) > 0) {
            ath = new Extreme(price.value(), price.at());
        }
        return ath;
    }

    private static Extreme lowAfter(List<Candle> history, Extreme ath, Price price) {
        Extreme low = null;
        for (Candle candle : history) {
            if (candle.openTime().isAfter(ath.at()) && (low == null || candle.low().compareTo(low.value()) < 0)) {
                low = new Extreme(candle.low(), candle.openTime());
            }
        }
        if (low == null || price.value().compareTo(low.value()) < 0) {
            low = new Extreme(price.value(), price.at());
        }
        return low;
    }

    private List<Point> points(Symbol symbol, HistoryRange range, Resolution resolution, List<Candle> daily,
                               Price price, Instant now) {
        Instant from = range.lookback().map(now::minus).orElse(Instant.EPOCH);
        List<Candle> series = resolution.timeframe() == Timeframe.D1
                ? daily
                : candles.findFrom(symbol, resolution.timeframe(), from.minus(resolution.timeframe().getDuration()));

        Map<Instant, Candle> sampled = new LinkedHashMap<>();
        for (Candle candle : series) {
            if (candle.closeTime().isAfter(from) && candle.closeTime().isBefore(price.at())) {
                Instant key = resolution.weekly()
                        ? CandleBuckets.bucketStart(Timeframe.W1, candle.openTime())
                        : candle.openTime();
                sampled.put(key, candle);
            }
        }
        List<Point> points = new ArrayList<>();
        sampled.values().forEach(c -> points.add(new Point(c.closeTime(), PortfolioMetrics.price(c.close()))));
        points.add(new Point(price.at(), PortfolioMetrics.price(price.value())));
        return points;
    }

    private static Change change(List<Point> points, Price price) {
        if (points.size() < 2) {
            return null;
        }
        BigDecimal first = points.getFirst().value();
        BigDecimal abs = price.value().subtract(first);
        return new Change(PortfolioMetrics.price(abs), PortfolioMetrics.pct(abs, first));
    }

    private static BigDecimal clamp(BigDecimal pct) {
        BigDecimal hundred = BigDecimal.valueOf(100).setScale(pct.scale());
        if (pct.signum() < 0) {
            return BigDecimal.ZERO.setScale(pct.scale());
        }
        return pct.compareTo(hundred) > 0 ? hundred : pct;
    }

    private static Candle last(List<Candle> candles) {
        return candles.getLast();
    }
}
