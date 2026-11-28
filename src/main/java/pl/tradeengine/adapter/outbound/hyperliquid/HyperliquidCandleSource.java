package pl.tradeengine.adapter.outbound.hyperliquid;

import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.CandleEntry;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleSource;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Historia świec z {@code candleSnapshot}.
 *
 * <p>Natywnie bierzemy tylko M1…D1. {@code 1w} Hyperliquid zaczyna się w czwartek (od epoki),
 * a TradingView w poniedziałek, więc W1 składamy z D1; D2 i D3 też, żeby jedna reguła wyrównania
 * ({@code CandleBuckets}) decydowała o wszystkich interwałach wielodniowych.
 */
public class HyperliquidCandleSource implements CandleSource {


    private static final Map<Timeframe, String> INTERVALS = new EnumMap<>(Map.ofEntries(
            Map.entry(Timeframe.M1, "1m"), Map.entry(Timeframe.M3, "3m"), Map.entry(Timeframe.M5, "5m"),
            Map.entry(Timeframe.M15, "15m"), Map.entry(Timeframe.M30, "30m"), Map.entry(Timeframe.H1, "1h"),
            Map.entry(Timeframe.H2, "2h"), Map.entry(Timeframe.H4, "4h"), Map.entry(Timeframe.H8, "8h"),
            Map.entry(Timeframe.H12, "12h"), Map.entry(Timeframe.D1, "1d")));

    private final HyperliquidClient client;
    private final String baseUrl;
    private final RequestWeightBudget budget;
    private final Clock clock;

    public HyperliquidCandleSource(HyperliquidClient client, String baseUrl, RequestWeightBudget budget, Clock clock) {
        this.client = client;
        this.baseUrl = baseUrl;
        this.budget = budget;
        this.clock = clock;
    }

    /** Kod interwału w API Hyperliquid, np. {@code "5m"}; dla interwału nienatywnego wyjątek. */
    public static String interval(Timeframe timeframe) {
        String interval = INTERVALS.get(timeframe);
        if (interval == null) {
            throw new IllegalArgumentException(timeframe + " nie jest pobierany natywnie z Hyperliquid");
        }
        return interval;
    }

    @Override
    public Set<Timeframe> nativeTimeframes() {
        return INTERVALS.keySet();
    }

    @Override
    public List<Candle> fetchClosed(Market market, Timeframe timeframe, Instant from) {
        String interval = interval(timeframe);
        Instant now = clock.instant();
        if (!from.isBefore(now)) {
            return List.of();
        }
        budget.acquire(BASE_WEIGHT);
        CandleEntry[] entries = client.candleSnapshot(baseUrl, market.coin(), interval,
                from.toEpochMilli(), now.toEpochMilli());
        budget.charge(itemWeight(entries.length));

        List<Candle> candles = new ArrayList<>(entries.length);
        for (CandleEntry entry : entries) {
            if (entry.t() == null || entry.o() == null || entry.h() == null || entry.l() == null
                    || entry.c() == null || entry.v() == null) {
                throw new HyperliquidException("Niepełna świeca " + market.coin() + " " + interval + ": " + entry);
            }
            Instant openTime = Instant.ofEpochMilli(entry.t());
            if (openTime.isBefore(from) || openTime.plus(timeframe.getDuration()).isAfter(now)) {
                continue;
            }
            candles.add(toCandle(market, timeframe, entry));
        }
        candles.sort(Comparator.comparing(Candle::openTime));
        return candles;
    }

    /**
     * Przelicza świecę Hyperliquid na domenową: cena razy mnożnik rynku, wolumen przez mnożnik
     * (1 {@code kPEPE} to 1000 PEPE, więc i wolumen liczony w sztukach jest 1000 razy większy).
     */
    public static Candle toCandle(Market market, Timeframe timeframe, CandleEntry entry) {
        BigDecimal m = market.priceMultiplier();
        boolean plain = m.compareTo(BigDecimal.ONE) == 0;
        return new Candle(market.symbol(), timeframe, Instant.ofEpochMilli(entry.t()),
                plain ? entry.o() : entry.o().multiply(m),
                plain ? entry.h() : entry.h().multiply(m),
                plain ? entry.l() : entry.l().multiply(m),
                plain ? entry.c() : entry.c().multiply(m),
                plain ? entry.v() : entry.v().divide(m, MathContext.DECIMAL128));
    }

    /** Część wagi {@code candleSnapshot} niezależna od odpowiedzi. */
    static final int BASE_WEIGHT = 20;

    /** Część zależna od odpowiedzi: 1 za każde rozpoczęte 60 świec. */
    static int itemWeight(int candles) {
        return (candles + 59) / 60;
    }
}
