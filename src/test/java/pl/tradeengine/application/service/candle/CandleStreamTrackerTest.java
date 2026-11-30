package pl.tradeengine.application.service.candle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class CandleStreamTrackerTest {

    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final Symbol BTC = new Symbol("BTC");
    private static final Instant T1430 = Instant.parse("2026-11-28T14:30:00Z");
    private static final Instant T1435 = Instant.parse("2026-11-28T14:35:00Z");

    private static Candle update(Symbol symbol, Instant open, String close) {
        BigDecimal c = new BigDecimal(close);
        return new Candle(symbol, Timeframe.M5, open, c, c, c, c, BigDecimal.ONE);
    }

    /** Nagrana ramka strumienia: kiedy przyszla i jaka swieca w niej byla. */
    private record Frame(Instant receivedAt, Candle candle) {
    }

    private static List<Frame> recordedFrames() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<Frame> frames = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                CandleStreamTrackerTest.class.getResourceAsStream("/hyperliquid/ws-candle-frames.txt"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#") || line.isBlank()) {
                    continue;
                }
                String[] parts = line.split("\t", 2);
                JsonNode frame = mapper.readTree(parts[1]);
                if (!"candle".equals(frame.path("channel").asText())) {
                    continue;
                }
                JsonNode d = frame.get("data");
                frames.add(new Frame(Instant.parse(parts[0]), new Candle(new Symbol(d.get("s").asText()), Timeframe.M5,
                        Instant.ofEpochMilli(d.get("t").asLong()),
                        new BigDecimal(d.get("o").asText()), new BigDecimal(d.get("h").asText()),
                        new BigDecimal(d.get("l").asText()), new BigDecimal(d.get("c").asText()),
                        new BigDecimal(d.get("v").asText()))));
            }
        }
        return frames;
    }

    /**
     * Odtwarza nagranie tak, jak zrobi to aplikacja: przed kazda ramka zegar "tyka" co sekunde
     * (closeDue), potem ramka idzie do onUpdate. Zwraca, kiedy i jak kazda swieca zostala oddana.
     */
    private static Map<String, Map.Entry<Instant, Candle>> replay(CandleStreamTracker tracker, List<Frame> frames,
                                                                  Instant until) {
        Map<String, Map.Entry<Instant, Candle>> handedOver = new LinkedHashMap<>();
        Instant clock = frames.get(0).receivedAt().truncatedTo(ChronoUnit.SECONDS);
        for (Frame frame : frames) {
            while (clock.isBefore(frame.receivedAt())) {
                for (Candle c : tracker.closeDue(clock)) {
                    handedOver.put(c.symbol().code() + "@" + c.openTime(), Map.entry(clock, c));
                }
                clock = clock.plusSeconds(1);
            }
            Instant at = frame.receivedAt();
            tracker.onUpdate(frame.candle()).ifPresent(c ->
                    handedOver.put(c.symbol().code() + "@" + c.openTime(), Map.entry(at, c)));
        }
        while (clock.isBefore(until)) {
            for (Candle c : tracker.closeDue(clock)) {
                handedOver.put(c.symbol().code() + "@" + c.openTime(), Map.entry(clock, c));
            }
            clock = clock.plusSeconds(1);
        }
        return handedOver;
    }

    @Test
    void theRecordedStream_handsOverEveryClosedCandleEqualToTheRestSnapshot() throws IOException {
        // Wartosci z candleSnapshot dla swiecy 14:30, pobrane po jej zamknieciu.
        Map<String, Map.Entry<Instant, Candle>> handed = replay(new CandleStreamTracker(GRACE), recordedFrames(),
                Instant.parse("2026-11-28T14:39:30Z"));

        assertSnapshot(handed.get("BTC@" + T1430).getValue(), "59272.0", "59286.0", "59235.0", "59250.0", "52.74217");
        assertSnapshot(handed.get("TRB@" + T1430).getValue(), "12.929", "12.966", "12.929", "12.966", "14.18");
        assertSnapshot(handed.get("kFLOKI@" + T1430).getValue(), "0.016032", "0.016051", "0.016032", "0.01605", "12464.0");
        // 14:35 jeszcze trwala, gdy nagranie sie skonczylo — nie moze byc oddana.
        assertThat(handed).doesNotContainKeys("BTC@" + T1435, "TRB@" + T1435, "kFLOKI@" + T1435);
    }

    @Test
    void theRecordedStream_closesQuietMarketsByTheClock_notByTheirFirstTradeOfTheNextCandle() throws IOException {
        // Nagranie: pierwsza aktualizacja nowej swiecy TRB przyszla 14:35:38, kFLOKI 14:35:29.
        // Zegar oddaje obie 5 s po granicy. BTC handluje stale — jego nowa swieca przyszla
        // 14:35:00.47, przed uplywem grace, wiec oddalo go przejscie.
        Map<String, Map.Entry<Instant, Candle>> handed = replay(new CandleStreamTracker(GRACE), recordedFrames(),
                Instant.parse("2026-11-28T14:39:30Z"));

        assertThat(handed.get("TRB@" + T1430).getKey()).isEqualTo(T1435.plus(GRACE));
        assertThat(handed.get("kFLOKI@" + T1430).getKey()).isEqualTo(T1435.plus(GRACE));
        assertThat(handed.get("BTC@" + T1430).getKey()).isBefore(T1435.plus(GRACE));
    }

    @Test
    void aNewCandlesUpdateHandsOverThePreviousOne() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);

        assertThat(tracker.onUpdate(update(BTC, T1430, "1"))).isEmpty();
        assertThat(tracker.onUpdate(update(BTC, T1430, "2"))).isEmpty();
        Optional<Candle> closed = tracker.onUpdate(update(BTC, T1435, "3"));

        assertThat(closed).hasValueSatisfying(c -> {
            assertThat(c.openTime()).isEqualTo(T1430);
            assertThat(c.close()).isEqualByComparingTo("2");
        });
    }

    @Test
    void theClockClosesACandleOnlyOnceTheGracePeriodHasPassed() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        tracker.onUpdate(update(BTC, T1430, "1"));

        assertThat(tracker.closeDue(T1435)).isEmpty();
        assertThat(tracker.closeDue(T1435.plus(GRACE).minusMillis(1))).isEmpty();
        assertThat(tracker.closeDue(T1435.plus(GRACE))).singleElement()
                .satisfies(c -> assertThat(c.openTime()).isEqualTo(T1430));
        assertThat(tracker.closeDue(T1435.plus(Duration.ofMinutes(1)))).isEmpty();
    }

    @Test
    void aLateUpdateOfAnAlreadyClosedCandleIsIgnored_andCounted() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        tracker.onUpdate(update(BTC, T1430, "1"));
        tracker.closeDue(T1435.plus(GRACE));

        assertThat(tracker.onUpdate(update(BTC, T1430, "9"))).isEmpty();
        // i nie wraca jako trwajaca: zegar nie odda jej drugi raz
        assertThat(tracker.closeDue(T1435.plus(Duration.ofMinutes(10)))).isEmpty();
        assertThat(tracker.lateUpdates()).isEqualTo(1);
    }

    @Test
    void anOutOfOrderOlderUpdateDoesNotReplaceTheCurrentCandle() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        tracker.onUpdate(update(BTC, T1435, "5"));

        assertThat(tracker.onUpdate(update(BTC, T1430, "1"))).isEmpty();
        assertThat(tracker.closeDue(T1435.plus(Duration.ofMinutes(5)).plus(GRACE))).singleElement()
                .satisfies(c -> assertThat(c.openTime()).isEqualTo(T1435));
    }

    @Test
    void clearDropsTheCandlesInProgress_soTheClockCannotCloseThemWithAStaleState() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        tracker.onUpdate(update(BTC, T1430, "1"));

        tracker.clear();

        assertThat(tracker.closeDue(T1435.plus(Duration.ofHours(1)))).isEmpty();
    }

    @Test
    void afterAReconnectTheInProgressCandleIsTakenFromItsFirstFullUpdate() {
        // Kazda aktualizacja niesie pelny stan od otwarcia, wiec po clear() wystarczy jedna.
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        tracker.onUpdate(update(BTC, T1430, "1"));
        tracker.clear();

        tracker.onUpdate(update(BTC, T1430, "7"));

        assertThat(tracker.closeDue(T1435.plus(GRACE))).singleElement()
                .satisfies(c -> assertThat(c.close()).isEqualByComparingTo("7"));
    }

    @Test
    void marketsAreTrackedIndependently() {
        CandleStreamTracker tracker = new CandleStreamTracker(GRACE);
        Symbol eth = new Symbol("ETH");
        tracker.onUpdate(update(BTC, T1430, "1"));
        tracker.onUpdate(update(eth, T1435, "1"));

        assertThat(tracker.closeDue(T1435.plus(GRACE))).extracting(c -> c.symbol().code()).containsExactly("BTC");
    }

    private static void assertSnapshot(Candle candle, String o, String h, String l, String c, String v) {
        assertThat(candle.openTime()).isEqualTo(T1430);
        assertThat(candle.open()).isEqualByComparingTo(o);
        assertThat(candle.high()).isEqualByComparingTo(h);
        assertThat(candle.low()).isEqualByComparingTo(l);
        assertThat(candle.close()).isEqualByComparingTo(c);
        assertThat(candle.volume()).isEqualByComparingTo(v);
    }
}
