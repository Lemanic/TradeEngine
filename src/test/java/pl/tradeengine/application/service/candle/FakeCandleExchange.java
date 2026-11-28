package pl.tradeengine.application.service.candle;

import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.CandleBuckets;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Gielda z syntetyczna historia M5 i natywnymi swiecami wyzszych interwalow, liczonymi
 * <b>niezaleznie</b> od CandleAggregator (zwykle grupowanie po CandleBuckets.bucketStart) — inaczej
 * test uslugi sprawdzalby agregator nim samym.
 *
 * <p>Jak Hyperliquid: oddaje tylko zamkniete swiece i najwyzej {@code historyCap} najnowszych
 * danego interwalu. Notuje kazde zapytanie i umie udawac awarie.
 */
public class FakeCandleExchange implements CandleSource {

    private static final Set<Timeframe> NATIVE = EnumSet.of(Timeframe.M5, Timeframe.M15, Timeframe.M30,
            Timeframe.H1, Timeframe.H2, Timeframe.H4, Timeframe.H8, Timeframe.H12, Timeframe.D1);

    private final Market market;
    private final Clock clock;
    private final int historyCap;
    private final TreeMap<Instant, Candle> m5 = new TreeMap<>();
    private final Set<Instant> hiddenM5 = new java.util.HashSet<>();
    public final List<String> calls = new ArrayList<>();
    public int failuresLeft;

    public FakeCandleExchange(Market market, Clock clock, Instant listedAt, int historyCap) {
        this.market = market;
        this.clock = clock;
        this.historyCap = historyCap;
        this.listedAt = listedAt;
    }

    private final Instant listedAt;

    /** Deterministyczna cena zalezna od czasu, zeby OHLC kazdej swiecy byly rozne. */
    private Candle syntheticM5(Instant open) {
        long k = open.getEpochSecond() / 300;
        BigDecimal base = BigDecimal.valueOf(1000 + (k * 37) % 101);
        BigDecimal close = base.add(BigDecimal.valueOf((k * 13) % 7 - 3));
        BigDecimal high = base.max(close).add(BigDecimal.valueOf(1 + k % 3));
        BigDecimal low = base.min(close).subtract(BigDecimal.valueOf(1 + k % 2));
        return new Candle(market.symbol(), Timeframe.M5, open, base, high, low, close, BigDecimal.valueOf(1 + k % 5));
    }

    /** Uzupelnia historie M5 az do teraz (wywolywac po przesunieciu zegara). */
    public void tradeUntilNow() {
        Instant now = clock.instant();
        Instant next = m5.isEmpty() ? listedAt : m5.lastKey().plus(Duration.ofMinutes(5));
        while (!next.plus(Duration.ofMinutes(5)).isAfter(now)) {
            m5.put(next, syntheticM5(next));
            next = next.plus(Duration.ofMinutes(5));
        }
    }

    /**
     * Ukrywa jedna M5 przed zapytaniami o M5 — natywne wyzsze interwaly dalej ja zawieraja, jak u
     * prawdziwego dostawcy, u ktorego zgubiona aktualizacja nie zmienia transakcji.
     */
    public void hideM5(Instant open) {
        hiddenM5.add(open);
    }

    public Candle m5At(Instant open) {
        return m5.get(open);
    }

    /** Natywna swieca interwalu, zlozona z historii M5 gieldy (wszystkie M5 okresu). */
    public List<Candle> nativeCandles(Timeframe tf) {
        Map<Instant, List<Candle>> buckets = new LinkedHashMap<>();
        for (Candle c : m5.values()) {
            buckets.computeIfAbsent(CandleBuckets.bucketStart(tf, c.openTime()), k -> new ArrayList<>()).add(c);
        }
        Instant now = clock.instant();
        List<Candle> out = new ArrayList<>();
        for (Map.Entry<Instant, List<Candle>> e : buckets.entrySet()) {
            Instant start = e.getKey();
            if (start.plus(tf.getDuration()).isAfter(now) || start.isBefore(listedAt)) {
                continue;
            }
            List<Candle> cs = e.getValue();
            BigDecimal high = cs.stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow();
            BigDecimal low = cs.stream().map(Candle::low).reduce(BigDecimal::min).orElseThrow();
            BigDecimal volume = cs.stream().map(Candle::volume).reduce(BigDecimal.ZERO, BigDecimal::add);
            out.add(new Candle(market.symbol(), tf, start, cs.get(0).open(), high, low, cs.get(cs.size() - 1).close(), volume));
        }
        return out;
    }

    @Override
    public Set<Timeframe> nativeTimeframes() {
        return NATIVE;
    }

    @Override
    public List<Candle> fetchClosed(Market requested, Timeframe tf, Instant from) {
        if (!NATIVE.contains(tf)) {
            throw new IllegalArgumentException(tf + " nienatywny");
        }
        calls.add(tf + " from " + from);
        if (failuresLeft > 0) {
            failuresLeft--;
            throw new IllegalStateException("gielda nie odpowiada");
        }
        Instant now = clock.instant();
        List<Candle> all = tf == Timeframe.M5
                ? m5.values().stream()
                        .filter(c -> !hiddenM5.contains(c.openTime()))
                        .filter(c -> !c.closeTime().isAfter(now))
                        .toList()
                : nativeCandles(tf);
        List<Candle> latest = all.subList(Math.max(0, all.size() - historyCap), all.size());
        return latest.stream().filter(c -> !c.openTime().isBefore(from)).toList();
    }

    public List<String> callsFor(Timeframe tf) {
        return calls.stream().filter(c -> c.startsWith(tf + " ")).toList();
    }
}
