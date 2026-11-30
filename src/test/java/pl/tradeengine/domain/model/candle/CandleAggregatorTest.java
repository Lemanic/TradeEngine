package pl.tradeengine.domain.model.candle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.CandleAggregator.AggregatedCandle;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CandleAggregatorTest {

    private static final Symbol BTC = new Symbol("BTCUSDT");
    private static final List<Timeframe> FROM_M5 = List.of(Timeframe.M15, Timeframe.M30, Timeframe.H1,
            Timeframe.H2, Timeframe.H4, Timeframe.H8, Timeframe.H12, Timeframe.D1);
    private static final List<Timeframe> FROM_D1 = List.of(Timeframe.D2, Timeframe.D3, Timeframe.W1);

    private static Candle candle(Timeframe tf, Instant open, String o, String h, String l, String c, String v) {
        return new Candle(BTC, tf, open, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l),
                new BigDecimal(c), new BigDecimal(v));
    }

    /** Ciag swiec zrodlowych z rosnaca cena, zeby open/close/high/low dalo sie odroznic. */
    private static List<Candle> series(Timeframe tf, Instant from, int count) {
        List<Candle> candles = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Instant open = from.plus(tf.getDuration().multipliedBy(i));
            int base = 100 + i;
            candles.add(candle(tf, open, base + ".0", (base + 2) + ".0", (base - 1) + ".0", (base + 1) + ".0", "1.5"));
        }
        return candles;
    }

    private static List<AggregatedCandle> feed(CandleAggregator aggregator, List<Candle> candles) {
        List<AggregatedCandle> out = new ArrayList<>();
        candles.forEach(c -> out.addAll(aggregator.add(c)));
        return out;
    }

    @Test
    void shouldBuildOneM15FromThreeM5_withOhlcvTakenTheRightWay() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        Instant open = Instant.parse("2026-11-28T10:00:00Z");

        assertThat(aggregator.add(candle(Timeframe.M5, open, "100", "105", "99", "104", "1"))).isEmpty();
        assertThat(aggregator.add(candle(Timeframe.M5, open.plusSeconds(300), "104", "110", "103", "108", "2"))).isEmpty();
        List<AggregatedCandle> closed = aggregator.add(candle(Timeframe.M5, open.plusSeconds(600), "108", "109", "95", "97", "3.5"));

        assertThat(closed).hasSize(1);
        AggregatedCandle m15 = closed.get(0);
        assertThat(m15.complete()).isTrue();
        assertThat(m15.candle()).isEqualTo(candle(Timeframe.M15, open, "100", "110", "95", "97", "6.5"));
    }

    @Test
    void shouldCloseEveryIntradayTimeframeOfAFullDay_allComplete() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, FROM_M5);

        List<AggregatedCandle> closed = feed(aggregator, series(Timeframe.M5, Instant.parse("2026-11-28T00:00:00Z"), 288));

        Map<Timeframe, Long> counts = closed.stream()
                .collect(Collectors.groupingBy(a -> a.candle().timeframe(), () -> new EnumMap<>(Timeframe.class), Collectors.counting()));
        assertThat(counts).containsExactlyInAnyOrderEntriesOf(Map.of(
                Timeframe.M15, 96L, Timeframe.M30, 48L, Timeframe.H1, 24L, Timeframe.H2, 12L,
                Timeframe.H4, 6L, Timeframe.H8, 3L, Timeframe.H12, 2L, Timeframe.D1, 1L));
        assertThat(closed).allMatch(AggregatedCandle::complete);
    }

    @Test
    void shouldEmitTheDayOnlyWithItsLastM5_andNotBefore() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.D1));
        List<Candle> day = series(Timeframe.M5, Instant.parse("2026-11-28T00:00:00Z"), 288);

        assertThat(feed(aggregator, day.subList(0, 287))).isEmpty();
        List<AggregatedCandle> closed = aggregator.add(day.get(287));

        assertThat(closed).singleElement().satisfies(d1 -> {
            assertThat(d1.candle().openTime()).isEqualTo(Instant.parse("2026-11-28T00:00:00Z"));
            assertThat(d1.candle().open()).isEqualByComparingTo("100");
            assertThat(d1.candle().close()).isEqualByComparingTo("388");
            assertThat(d1.candle().high()).isEqualByComparingTo("389");
            assertThat(d1.candle().low()).isEqualByComparingTo("99");
            assertThat(d1.candle().volume()).isEqualByComparingTo("432");
        });
    }

    @Test
    void shouldMatchTheNativeHyperliquidCandles_onARealDay() throws IOException {
        // Prawdziwa doba BTC 2026-11-20 z candleSnapshot: 288 M5 skladamy i porownujemy z natywnymi
        // H1 i D1 z tego samego API. Wolumen poza porownaniem — HL zaokragla go w kazdej swiecy
        // osobno, wiec suma 12 zaokraglen moze sie roznic od zaokraglenia sumy na ostatnim miejscu.
        JsonNode day = load("/hyperliquid/btc-2026-11-20-candles.json");
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.H1, Timeframe.D1));

        List<AggregatedCandle> closed = feed(aggregator, parse(day.get("m5"), Timeframe.M5));

        List<Candle> h1 = closed.stream().map(AggregatedCandle::candle).filter(c -> c.timeframe() == Timeframe.H1).toList();
        List<Candle> d1 = closed.stream().map(AggregatedCandle::candle).filter(c -> c.timeframe() == Timeframe.D1).toList();
        assertThat(closed).allMatch(AggregatedCandle::complete);
        assertSameOhlc(h1, parse(day.get("h1"), Timeframe.H1));
        assertSameOhlc(d1, parse(day.get("d1"), Timeframe.D1));
    }

    @Test
    void shouldIgnoreACandleThatIsNotLaterThanTheLastOne() {
        // Uzupelnianie dziur i restart moga podac te sama swiece drugi raz — nie moze sie zliczyc dwa razy.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        List<Candle> three = series(Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z"), 3);

        aggregator.add(three.get(0));
        aggregator.add(three.get(1));
        assertThat(aggregator.add(three.get(1))).isEmpty();
        assertThat(aggregator.add(three.get(0))).isEmpty();
        List<AggregatedCandle> closed = aggregator.add(three.get(2));

        assertThat(closed).singleElement().satisfies(m15 -> {
            assertThat(m15.complete()).isTrue();
            assertThat(m15.candle().volume()).isEqualByComparingTo("4.5");
        });
    }

    @Test
    void shouldMarkTheBucketIncomplete_whenAMiddleCandleIsMissing() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        List<Candle> three = series(Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z"), 3);

        aggregator.add(three.get(0));
        List<AggregatedCandle> closed = aggregator.add(three.get(2));

        assertThat(closed).singleElement().satisfies(m15 -> assertThat(m15.complete()).isFalse());
    }

    @Test
    void shouldMarkTheBucketIncomplete_whenItsFirstCandleIsMissing() {
        // Brak pierwszej swiecy to zly open, nawet jesli reszta jest.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        List<Candle> three = series(Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z"), 3);

        aggregator.add(three.get(1));
        List<AggregatedCandle> closed = aggregator.add(three.get(2));

        assertThat(closed).singleElement().satisfies(m15 -> {
            assertThat(m15.complete()).isFalse();
            assertThat(m15.candle().openTime()).isEqualTo(Instant.parse("2026-11-28T10:00:00Z"));
        });
    }

    @Test
    void shouldReleaseTheBucketAsIncomplete_whenItsLastCandleNeverCame() {
        // 10:10 zginela, przychodzi 10:15 z nastepnej M15 — poprzednia M15 wychodzi od razu, jako niepelna.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        List<Candle> four = series(Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z"), 4);

        aggregator.add(four.get(0));
        aggregator.add(four.get(1));
        List<AggregatedCandle> closed = aggregator.add(four.get(3));

        assertThat(closed).singleElement().satisfies(m15 -> {
            assertThat(m15.candle().openTime()).isEqualTo(Instant.parse("2026-11-28T10:00:00Z"));
            assertThat(m15.complete()).isFalse();
        });
    }

    @Test
    void shouldReportOnlyTheAffectedBuckets_asIncomplete() {
        // Dziura w 10:05 psuje M15 10:00 i H1 10:00, ale nie M15 10:15.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15, Timeframe.H1));
        List<Candle> hour = new ArrayList<>(series(Timeframe.M5, Instant.parse("2026-11-28T10:00:00Z"), 12));
        hour.remove(1);

        List<AggregatedCandle> closed = feed(aggregator, hour);

        assertThat(closed).extracting(a -> a.candle().timeframe() + "@" + a.candle().openTime() + "=" + a.complete())
                .containsExactly(
                        "M15@2026-11-28T10:00:00Z=false",
                        "M15@2026-11-28T10:15:00Z=true",
                        "M15@2026-11-28T10:30:00Z=true",
                        "M15@2026-11-28T10:45:00Z=true",
                        "H1@2026-11-28T10:00:00Z=false");
    }

    @Test
    void shouldStartFeedingMidBucket_andReportThatFirstBucketIncomplete() {
        // Tak wyglada start aplikacji w srodku godziny bez historii w bazie.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.H1));

        List<AggregatedCandle> closed = feed(aggregator, series(Timeframe.M5, Instant.parse("2026-11-28T10:30:00Z"), 18));

        assertThat(closed).extracting(AggregatedCandle::complete).containsExactly(false, true);
    }

    @Test
    void shouldBuildAMondayWeekFromSevenDailyCandles() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.D1, FROM_D1);

        List<AggregatedCandle> closed = feed(aggregator, series(Timeframe.D1, Instant.parse("2026-11-23T00:00:00Z"), 7));

        List<AggregatedCandle> weeks = closed.stream().filter(a -> a.candle().timeframe() == Timeframe.W1).toList();
        assertThat(weeks).singleElement().satisfies(w1 -> {
            assertThat(w1.complete()).isTrue();
            assertThat(w1.candle().openTime()).isEqualTo(Instant.parse("2026-11-23T00:00:00Z"));
            assertThat(w1.candle().closeTime()).isEqualTo(Instant.parse("2026-11-30T00:00:00Z"));
        });
    }

    @Test
    void shouldNotCloseTheWeekOnThursday_whereTheHyperliquidWeekEnds() {
        // Pon-sr: zadna W1 jeszcze nie wychodzi, mimo ze 1w z HL zamyka sie w czwartek o polnocy.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.D1, List.of(Timeframe.W1));

        assertThat(feed(aggregator, series(Timeframe.D1, Instant.parse("2026-11-23T00:00:00Z"), 4))).isEmpty();
    }

    @Test
    void shouldBuildD2AndD3OnTheirEpochAlignedDays() {
        // Od 2026-11-21 (dzien epoki 20778, podzielny przez 2 i 3) przez 6 dni: 3 x D2, 2 x D3.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.D1, List.of(Timeframe.D2, Timeframe.D3));

        List<AggregatedCandle> closed = feed(aggregator, series(Timeframe.D1, Instant.parse("2026-11-21T00:00:00Z"), 6));

        assertThat(closed).extracting(a -> a.candle().timeframe() + "@" + a.candle().openTime().toString().substring(0, 10))
                .containsExactly("D2@2026-11-21", "D3@2026-11-21", "D2@2026-11-23", "D2@2026-11-25", "D3@2026-11-24");
        assertThat(closed).allMatch(AggregatedCandle::complete);
    }

    @Test
    void shouldRejectACandleOfAnotherTimeframeOrSymbol() {
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        Instant open = Instant.parse("2026-11-28T10:00:00Z");

        assertThatThrownBy(() -> aggregator.add(candle(Timeframe.M15, open, "1", "1", "1", "1", "1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> aggregator.add(new Candle(new Symbol("ETHUSDT"), Timeframe.M5, open,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectATargetThatIsNotBuiltFromWholeSourceCandles() {
        assertThatThrownBy(() -> new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M3)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CandleAggregator(BTC, Timeframe.D2, List.of(Timeframe.D3)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldKeepSeparateBucketsPerTarget_whenAGapSpansSeveralBoundaries() {
        // Przerwa 10:05-11:55 (np. wylaczona aplikacja bez uzupelnienia): nie powstaja zadne
        // swiece "pomiedzy" — tylko te, ktore mialy jakakolwiek swiece zrodlowa.
        CandleAggregator aggregator = new CandleAggregator(BTC, Timeframe.M5, List.of(Timeframe.M15));
        Instant ten = Instant.parse("2026-11-28T10:00:00Z");

        aggregator.add(candle(Timeframe.M5, ten, "1", "1", "1", "1", "1"));
        List<AggregatedCandle> closed = aggregator.add(candle(Timeframe.M5, ten.plus(Duration.ofHours(2)), "2", "2", "2", "2", "1"));

        assertThat(closed).singleElement().satisfies(m15 -> {
            assertThat(m15.candle().openTime()).isEqualTo(ten);
            assertThat(m15.complete()).isFalse();
        });
    }

    private static void assertSameOhlc(List<Candle> built, List<Candle> nativeCandles) {
        assertThat(built).hasSameSizeAs(nativeCandles);
        for (int i = 0; i < built.size(); i++) {
            Candle a = built.get(i);
            Candle b = nativeCandles.get(i);
            assertThat(a.openTime()).isEqualTo(b.openTime());
            assertThat(a.open()).as("open %s", a.openTime()).isEqualByComparingTo(b.open());
            assertThat(a.high()).as("high %s", a.openTime()).isEqualByComparingTo(b.high());
            assertThat(a.low()).as("low %s", a.openTime()).isEqualByComparingTo(b.low());
            assertThat(a.close()).as("close %s", a.openTime()).isEqualByComparingTo(b.close());
        }
    }

    private static JsonNode load(String resource) throws IOException {
        try (InputStream in = CandleAggregatorTest.class.getResourceAsStream(resource)) {
            return new ObjectMapper().readTree(in);
        }
    }

    private static List<Candle> parse(JsonNode array, Timeframe tf) {
        List<Candle> candles = new ArrayList<>();
        array.forEach(n -> candles.add(new Candle(BTC, tf, Instant.ofEpochMilli(n.get("t").asLong()),
                new BigDecimal(n.get("o").asText()), new BigDecimal(n.get("h").asText()),
                new BigDecimal(n.get("l").asText()), new BigDecimal(n.get("c").asText()),
                new BigDecimal(n.get("v").asText()))));
        return candles;
    }
}
