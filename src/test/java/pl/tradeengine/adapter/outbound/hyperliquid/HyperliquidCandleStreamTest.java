package pl.tradeengine.adapter.outbound.hyperliquid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleStream;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Strumien na atrapie WebSocketu: subskrypcje, nagrane ramki, ponowne laczenie i wykrywanie
 * martwego polaczenia. Nic tu nie laczy sie z siecia.
 */
class HyperliquidCandleStreamTest {

    private static final URI WS = URI.create("wss://api.hyperliquid.test/ws");
    private static final Duration PING = Duration.ofSeconds(50);
    private static final List<Market> MARKETS = List.of(
            new Market("BTC", new Symbol("BTCUSDT"), BigDecimal.ONE),
            new Market("kFLOKI", new Symbol("FLOKIUSDT"), new BigDecimal("0.001")),
            new Market("TRB", new Symbol("TRBUSDT"), BigDecimal.ONE),
            new Market("xyz:XYZ100", new Symbol("XYZ100"), BigDecimal.ONE));

    /** WebSocket, ktory zapamietuje, co wyslano, i nic nie robi naprawde. */
    private static final class FakeSocket implements WebSocket {
        final List<String> sent = new ArrayList<>();
        boolean aborted;
        Integer closeCode;

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            sent.add(data.toString());
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            closeCode = statusCode;
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void request(long n) {
        }

        @Override
        public String getSubprotocol() {
            return "";
        }

        @Override
        public boolean isOutputClosed() {
            return closeCode != null;
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }

        @Override
        public void abort() {
            aborted = true;
        }
    }

    /** Laczenie: kazda proba dostaje swoj socket i listener; wynik ustawia test. */
    private static final class FakeConnector implements HyperliquidCandleStream.Connector {
        final List<FakeSocket> sockets = new ArrayList<>();
        final List<WebSocket.Listener> listeners = new ArrayList<>();
        boolean fail;

        @Override
        public CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener) {
            listeners.add(listener);
            if (fail) {
                sockets.add(null);
                return CompletableFuture.failedFuture(new java.io.IOException("connection refused"));
            }
            FakeSocket socket = new FakeSocket();
            sockets.add(socket);
            listener.onOpen(socket);
            return CompletableFuture.completedFuture(socket);
        }

        FakeSocket socket() {
            return sockets.get(sockets.size() - 1);
        }

        WebSocket.Listener listener() {
            return listeners.get(listeners.size() - 1);
        }
    }

    /** Zadania odkladane do recznego uruchomienia. */
    private static final class ManualScheduler implements HyperliquidCandleStream.Scheduler {
        record Task(Runnable task, Duration delay, boolean repeating, boolean[] cancelled) {
        }

        final List<Task> tasks = new ArrayList<>();

        @Override
        public HyperliquidCandleStream.Cancellable schedule(Runnable task, Duration delay) {
            boolean[] cancelled = {false};
            tasks.add(new Task(task, delay, false, cancelled));
            return () -> cancelled[0] = true;
        }

        @Override
        public HyperliquidCandleStream.Cancellable scheduleAtFixedRate(Runnable task, Duration period) {
            boolean[] cancelled = {false};
            tasks.add(new Task(task, period, true, cancelled));
            return () -> cancelled[0] = true;
        }

        List<Duration> reconnectDelays() {
            return tasks.stream().filter(t -> !t.repeating()).map(Task::delay).toList();
        }

        /** Uruchamia ostatnie zaplanowane jednorazowe zadanie (ponowne laczenie). */
        void runLastReconnect() {
            for (int i = tasks.size() - 1; i >= 0; i--) {
                Task t = tasks.get(i);
                if (!t.repeating() && !t.cancelled()[0]) {
                    tasks.remove(i);
                    t.task().run();
                    return;
                }
            }
            throw new AssertionError("brak zaplanowanego laczenia");
        }

        /** Uruchamia aktywny ping. */
        void runPinger() {
            tasks.stream().filter(t -> t.repeating() && !t.cancelled()[0]).reduce((a, b) -> b)
                    .orElseThrow(() -> new AssertionError("brak aktywnego pingu")).task().run();
        }

        long activePingers() {
            return tasks.stream().filter(t -> t.repeating() && !t.cancelled()[0]).count();
        }
    }

    private static final class RecordingListener implements CandleStream.Listener {
        final List<Candle> updates = new ArrayList<>();
        int connected;
        int disconnected;

        @Override
        public void onUpdate(Candle update) {
            updates.add(update);
        }

        @Override
        public void onConnected() {
            connected++;
        }

        @Override
        public void onDisconnected() {
            disconnected++;
        }
    }

    private static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-11-28T14:32:56Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private FakeConnector connector;
    private ManualScheduler scheduler;
    private MovableClock clock;
    private RecordingListener listener;
    private HyperliquidCandleStream stream;

    @BeforeEach
    void setUp() {
        connector = new FakeConnector();
        scheduler = new ManualScheduler();
        clock = new MovableClock();
        listener = new RecordingListener();
        stream = new HyperliquidCandleStream(WS, connector, scheduler, clock, PING, Duration.ofSeconds(60));
    }

    private static List<String> recordedFrames() throws IOException {
        List<String> frames = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                HyperliquidCandleStreamTest.class.getResourceAsStream("/hyperliquid/ws-candle-frames.txt"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("#") && !line.isBlank()) {
                    frames.add(line.split("\t", 2)[1]);
                }
            }
        }
        return frames;
    }

    private void receive(String text) {
        connector.listener().onText(connector.socket(), text, true);
    }

    @Test
    void subscribesToTheFiveMinuteCandleOfEveryMarket_thenReportsConnected() throws IOException {
        stream.connect(MARKETS, listener);

        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> sent = new ArrayList<>();
        for (String text : connector.socket().sent) {
            sent.add(mapper.readTree(text));
        }
        assertThat(sent).hasSize(4).allSatisfy(json -> {
            assertThat(json.get("method").asText()).isEqualTo("subscribe");
            assertThat(json.at("/subscription/type").asText()).isEqualTo("candle");
            assertThat(json.at("/subscription/interval").asText()).isEqualTo("5m");
        });
        assertThat(sent).extracting(json -> json.at("/subscription/coin").asText())
                .containsExactly("BTC", "kFLOKI", "TRB", "xyz:XYZ100");
        assertThat(listener.connected).isEqualTo(1);
        assertThat(scheduler.activePingers()).isEqualTo(1);
    }

    @Test
    void passesOnEveryRecordedCandleUpdate_andIgnoresAcknowledgementsAndPongs() throws IOException {
        stream.connect(MARKETS, listener);
        List<String> frames = recordedFrames();

        frames.forEach(this::receive);

        long candleFrames = frames.stream().filter(f -> f.contains("\"channel\":\"candle\"")).count();
        assertThat(listener.updates).hasSize((int) candleFrames);
        assertThat(listener.updates).allMatch(c -> c.timeframe() == Timeframe.M5);
        assertThat(listener.updates).extracting(c -> c.symbol().code()).containsOnly("BTCUSDT", "FLOKIUSDT", "TRBUSDT");
    }

    @Test
    void convertsAThousandTokenMarketToThePriceOfOneToken() {
        stream.connect(MARKETS, listener);

        receive("""
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"kFLOKI","i":"5m",\
                "o":"0.016032","c":"0.01605","h":"0.016051","l":"0.016032","v":"12464.0","n":9}}""");

        Candle candle = listener.updates.get(0);
        assertThat(candle.symbol()).isEqualTo(new Symbol("FLOKIUSDT"));
        assertThat(candle.openTime()).isEqualTo(Instant.parse("2026-11-28T14:30:00Z"));
        assertThat(candle.open()).isEqualByComparingTo("0.000016032");
        assertThat(candle.close()).isEqualByComparingTo("0.00001605");
        assertThat(candle.volume()).isEqualByComparingTo("12464000");
    }

    @Test
    void reassemblesAFrameThatArrivesInPieces() {
        stream.connect(MARKETS, listener);
        String frame = """
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"BTC","i":"5m",\
                "o":"1","c":"2","h":"3","l":"0.5","v":"4","n":1}}""";

        connector.listener().onText(connector.socket(), frame.substring(0, 40), false);
        assertThat(listener.updates).isEmpty();
        connector.listener().onText(connector.socket(), frame.substring(40), true);

        assertThat(listener.updates).singleElement().satisfies(c -> assertThat(c.high()).isEqualByComparingTo("3"));
    }

    @Test
    void survivesGarbage_andKeepsProcessingWhatComesAfter() {
        stream.connect(MARKETS, listener);

        receive("not json at all");
        receive("{\"channel\":\"candle\",\"data\":{\"t\":\"nope\"}}");
        receive("{\"channel\":\"error\",\"data\":\"Invalid subscription\"}");
        receive("""
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"BTC","i":"5m",\
                "o":"1","c":"1","h":"1","l":"1","v":"1","n":1}}""");

        assertThat(listener.updates).hasSize(1);
    }

    @Test
    void ignoresCoinsItDidNotSubscribe_andOtherIntervals() {
        stream.connect(MARKETS, listener);

        receive("""
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"ETH","i":"5m",\
                "o":"1","c":"1","h":"1","l":"1","v":"1","n":1}}""");
        receive("""
                {"channel":"candle","data":{"t":1795875600000,"T":1795879199999,"s":"BTC","i":"1h",\
                "o":"1","c":"1","h":"1","l":"1","v":"1","n":1}}""");

        assertThat(listener.updates).isEmpty();
    }

    @Test
    void whenTheServerCloses_reportsDisconnected_andReconnectsWithGrowingDelays() {
        stream.connect(MARKETS, listener);

        connector.listener().onClose(connector.socket(), 1006, "gone");
        assertThat(listener.disconnected).isEqualTo(1);
        assertThat(scheduler.activePingers()).isZero();

        connector.fail = true;
        scheduler.runLastReconnect();
        scheduler.runLastReconnect();
        connector.fail = false;
        scheduler.runLastReconnect();

        assertThat(scheduler.reconnectDelays()).isEmpty();
        assertThat(connector.sockets).hasSize(4);
        assertThat(listener.connected).isEqualTo(2);
        assertThat(connector.socket().sent).hasSize(4);
    }

    @Test
    void reconnectDelaysDoubleUpToTheCap_andResetAfterASuccessfulConnection() {
        stream.connect(MARKETS, listener);
        connector.fail = true;
        connector.listener().onClose(connector.socket(), 1006, "gone");
        List<Duration> delays = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            delays.add(scheduler.reconnectDelays().get(0));
            scheduler.runLastReconnect();
        }
        assertThat(delays).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4),
                Duration.ofSeconds(8), Duration.ofSeconds(16), Duration.ofSeconds(32), Duration.ofSeconds(60),
                Duration.ofSeconds(60));

        connector.fail = false;
        scheduler.runLastReconnect();
        connector.listener().onClose(connector.socket(), 1006, "gone again");

        assertThat(scheduler.reconnectDelays()).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void aFailedFirstConnectionIsRetried_withoutReportingConnected() {
        connector.fail = true;

        stream.connect(MARKETS, listener);

        assertThat(listener.connected).isZero();
        assertThat(listener.disconnected).isZero();
        assertThat(scheduler.reconnectDelays()).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void pingsWhileMessagesKeepComing() {
        stream.connect(MARKETS, listener);
        clock.now = clock.now.plus(PING);
        receive("{\"channel\":\"pong\"}");

        scheduler.runPinger();

        assertThat(connector.socket().sent).last().isEqualTo("{\"method\":\"ping\"}");
        assertThat(connector.socket().aborted).isFalse();
    }

    @Test
    void aSilentConnectionIsTreatedAsDead_abortedAndReplaced() {
        stream.connect(MARKETS, listener);
        clock.now = clock.now.plus(PING.multipliedBy(2)).plusSeconds(1);

        scheduler.runPinger();

        assertThat(connector.socket().aborted).isTrue();
        assertThat(listener.disconnected).isEqualTo(1);
        assertThat(scheduler.reconnectDelays()).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void callbacksFromAReplacedSocketAreIgnored() {
        stream.connect(MARKETS, listener);
        WebSocket.Listener oldListener = connector.listener();
        FakeSocket oldSocket = connector.socket();
        oldListener.onClose(oldSocket, 1006, "gone");
        scheduler.runLastReconnect();

        oldListener.onClose(oldSocket, 1006, "late duplicate");
        oldListener.onError(oldSocket, new IllegalStateException("late"));

        assertThat(listener.disconnected).isEqualTo(1);
        assertThat(scheduler.reconnectDelays()).isEmpty();
    }

    @Test
    void afterCloseNothingReconnects() {
        stream.connect(MARKETS, listener);
        FakeSocket socket = connector.socket();

        stream.close();
        connector.listener().onClose(socket, 1000, "bye");

        assertThat(socket.closeCode).isEqualTo(WebSocket.NORMAL_CLOSURE);
        assertThat(listener.disconnected).isZero();
        assertThat(scheduler.reconnectDelays()).isEmpty();
        assertThat(scheduler.activePingers()).isZero();
    }

    @Test
    void aMessageStillInFlightAfterCloseIsNotPassedOn() {
        stream.connect(MARKETS, listener);
        WebSocket.Listener socketListener = connector.listener();
        FakeSocket socket = connector.socket();

        stream.close();
        socketListener.onText(socket, """
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"BTC","i":"5m",\
                "o":"1","c":"1","h":"1","l":"1","v":"1","n":1}}""", true);

        assertThat(listener.updates).isEmpty();
    }

    @Test
    void aConnectorThatThrowsIsRetriedLikeAFailedConnection() {
        HyperliquidCandleStream throwing = new HyperliquidCandleStream(WS, (uri, l) -> {
            throw new IllegalArgumentException("bad uri");
        }, scheduler, clock, PING, Duration.ofSeconds(60));

        throwing.connect(MARKETS, listener);

        assertThat(scheduler.reconnectDelays()).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void anExceptionInTheListenerDoesNotBreakTheStream() {
        List<Candle> seen = new ArrayList<>();
        CandleStream.Listener throwing = new CandleStream.Listener() {
            @Override
            public void onUpdate(Candle update) {
                seen.add(update);
                throw new IllegalStateException("boom");
            }

            @Override
            public void onConnected() {
            }

            @Override
            public void onDisconnected() {
            }
        };
        stream.connect(MARKETS, throwing);
        String frame = """
                {"channel":"candle","data":{"t":1795876200000,"T":1795876499999,"s":"BTC","i":"5m",\
                "o":"1","c":"1","h":"1","l":"1","v":"1","n":1}}""";

        CompletionStage<?> first = connector.listener().onText(connector.socket(), frame, true);
        connector.listener().onText(connector.socket(), frame, true);

        assertThat(first).isNull();
        assertThat(seen).hasSize(2);
    }
}
