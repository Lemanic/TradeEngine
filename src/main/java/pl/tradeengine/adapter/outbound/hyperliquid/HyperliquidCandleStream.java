package pl.tradeengine.adapter.outbound.hyperliquid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.CandleEntry;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.candle.CandleStream;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Świece M5 na żywo z {@code wss://api.hyperliquid.xyz/ws}, kanał {@code candle}. Bez klucza, a
 * subskrypcje mają własny limit (1000 na IP) i nie zużywają wagi REST.
 *
 * <p>Co pokazało nagranie z 2026-11-28 (zapisane w {@code src/test/resources/hyperliquid}):
 * <ul>
 *     <li>aktualizacja przychodzi przy każdej transakcji i niesie pełny stan świecy;</li>
 *     <li>na granicy świecy nie przychodzi nic — dlatego zamykanie zegarem jest po stronie
 *     {@code CandleStreamTracker}, a nie tutaj;</li>
 *     <li>po subskrypcji przychodzi {@code subscriptionResponse}, na ping — {@code pong}.</li>
 * </ul>
 *
 * <p>Połączenie pilnuje się samo: ping co {@code pingInterval} (serwer zamyka połączenie, z którego
 * długo nic nie wyszło), a jeśli przez dwa takie okresy nie przyszła żadna wiadomość, połączenie
 * jest uznane za martwe i zrywane. Po każdym zerwaniu — ponowna próba po 1 s, 2 s, 4 s… do
 * {@code maxBackoff}.
 */
public class HyperliquidCandleStream implements CandleStream {

    private static final Logger log = LoggerFactory.getLogger(HyperliquidCandleStream.class);
    private static final String INTERVAL = "5m";

    /** Otwiera WebSocket — wydzielone, żeby testy nie łączyły się z siecią. */
    @FunctionalInterface
    public interface Connector {
        CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener);
    }

    /** Planowanie zadań — wydzielone, żeby testy uruchamiały je ręcznie. */
    public interface Scheduler {
        Cancellable schedule(Runnable task, Duration delay);

        Cancellable scheduleAtFixedRate(Runnable task, Duration period);
    }

    @FunctionalInterface
    public interface Cancellable {
        void cancel();
    }

    public static Connector connector(HttpClient client) {
        return (uri, listener) -> client.newWebSocketBuilder().buildAsync(uri, listener);
    }

    public static Scheduler scheduler(ScheduledExecutorService executor) {
        return new Scheduler() {
            @Override
            public Cancellable schedule(Runnable task, Duration delay) {
                ScheduledFuture<?> f = executor.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
                return () -> f.cancel(false);
            }

            @Override
            public Cancellable scheduleAtFixedRate(Runnable task, Duration period) {
                ScheduledFuture<?> f = executor.scheduleAtFixedRate(task, period.toMillis(), period.toMillis(),
                        TimeUnit.MILLISECONDS);
                return () -> f.cancel(false);
            }
        };
    }

    private final URI uri;
    private final Connector connector;
    private final Scheduler scheduler;
    private final Clock clock;
    private final Duration pingInterval;
    private final Duration maxBackoff;
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile Map<String, Market> marketsByCoin = Map.of();
    private volatile Listener listener;
    private volatile boolean closed;
    private long generation;
    private int failures;
    private WebSocket socket;
    private CompletableFuture<WebSocket> sends;
    private Cancellable pinger;
    private volatile Instant lastMessage;

    public HyperliquidCandleStream(URI uri, Connector connector, Scheduler scheduler, Clock clock,
                                   Duration pingInterval, Duration maxBackoff) {
        this.uri = uri;
        this.connector = connector;
        this.scheduler = scheduler;
        this.clock = clock;
        this.pingInterval = pingInterval;
        this.maxBackoff = maxBackoff;
    }

    @Override
    public synchronized void connect(List<Market> markets, Listener listener) {
        Map<String, Market> byCoin = new LinkedHashMap<>();
        markets.forEach(market -> byCoin.put(market.coin(), market));
        this.marketsByCoin = Collections.unmodifiableMap(byCoin);
        this.listener = listener;
        this.closed = false;
        open();
    }

    @Override
    public synchronized void close() {
        closed = true;
        generation++;
        stopPinging();
        if (socket != null) {
            WebSocket closing = socket;
            socket = null;
            send(closing, null).whenComplete((ws, error) -> closing.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown"));
        }
    }

    private synchronized void open() {
        if (closed) {
            return;
        }
        long attempt = ++generation;
        CompletableFuture<WebSocket> connecting;
        try {
            connecting = connector.connect(uri, new SocketListener(attempt));
        } catch (RuntimeException e) {
            connecting = CompletableFuture.failedFuture(e);
        }
        connecting.whenComplete((ws, error) -> opened(attempt, ws, error));
    }

    private synchronized void opened(long attempt, WebSocket ws, Throwable error) {
        if (attempt != generation || closed) {
            if (ws != null) {
                ws.abort();
            }
            return;
        }
        if (error != null) {
            log.warn("Nie udalo sie polaczyc z {}: {}", uri, error.toString());
            scheduleReconnect();
            return;
        }
        socket = ws;
        sends = CompletableFuture.completedFuture(ws);
        lastMessage = clock.instant();
        for (String coin : marketsByCoin.keySet()) {
            send(ws, subscription(coin));
        }
        sends.whenComplete((ignored, sendError) -> subscribed(attempt, sendError));
        pinger = scheduler.scheduleAtFixedRate(() -> pingOrDrop(attempt), pingInterval);
    }

    private synchronized void subscribed(long attempt, Throwable sendError) {
        if (attempt != generation || closed) {
            return;
        }
        if (sendError != null) {
            dropped(attempt, "subskrypcja nie wyszla: " + sendError);
            return;
        }
        failures = 0;
        log.info("Strumien swiec Hyperliquid polaczony, {} rynkow", marketsByCoin.size());
        listener.onConnected();
    }

    /**
     * Wysyłki muszą iść po kolei — {@link WebSocket} rzuca wyjątek, gdy następna zaczyna się przed
     * zakończeniem poprzedniej — więc każda dopina się do łańcucha.
     */
    private synchronized CompletableFuture<WebSocket> send(WebSocket ws, String text) {
        if (sends == null) {
            sends = CompletableFuture.completedFuture(ws);
        }
        if (text != null) {
            sends = sends.thenCompose(w -> ws.sendText(text, true));
        }
        return sends;
    }

    private synchronized void pingOrDrop(long attempt) {
        if (attempt != generation || socket == null) {
            return;
        }
        Duration silence = Duration.between(lastMessage, clock.instant());
        if (silence.compareTo(pingInterval.multipliedBy(2)) > 0) {
            log.warn("Strumien swiec milczy od {} — zrywam i lacze ponownie", silence);
            socket.abort();
            dropped(attempt, "brak wiadomosci od " + silence);
            return;
        }
        send(socket, "{\"method\":\"ping\"}");
    }

    private synchronized void dropped(long attempt, String reason) {
        if (attempt != generation || closed) {
            return;
        }
        generation++;
        stopPinging();
        socket = null;
        sends = null;
        log.warn("Strumien swiec Hyperliquid zerwany: {}", reason);
        listener.onDisconnected();
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        failures++;
        long seconds = 1L << Math.min(failures - 1, 20);
        Duration delay = Duration.ofSeconds(seconds);
        if (delay.compareTo(maxBackoff) > 0) {
            delay = maxBackoff;
        }
        scheduler.schedule(this::open, delay);
    }

    private void stopPinging() {
        if (pinger != null) {
            pinger.cancel();
            pinger = null;
        }
    }

    private String subscription(String coin) {
        return mapper.createObjectNode()
                .put("method", "subscribe")
                .set("subscription", mapper.createObjectNode()
                        .put("type", "candle")
                        .put("coin", coin)
                        .put("interval", INTERVAL))
                .toString();
    }

    private void handle(String text) {
        if (closed) {
            return;
        }
        lastMessage = clock.instant();
        JsonNode message;
        try {
            message = mapper.readTree(text);
        } catch (Exception e) {
            log.warn("Nieczytelna wiadomosc strumienia swiec: {}", text.length() > 200 ? text.substring(0, 200) : text);
            return;
        }
        String channel = message.path("channel").asText();
        if ("error".equals(channel)) {
            log.warn("Hyperliquid zglosil blad strumienia: {}", message.path("data"));
            return;
        }
        if (!"candle".equals(channel)) {
            return;
        }
        CandleEntry entry;
        try {
            entry = mapper.treeToValue(message.get("data"), CandleEntry.class);
        } catch (Exception e) {
            log.warn("Nieczytelna swieca w strumieniu: {}", message.path("data"));
            return;
        }
        Market market = entry == null ? null : marketsByCoin.get(entry.s());
        if (market == null || !INTERVAL.equals(entry.i()) || entry.t() == null || entry.o() == null
                || entry.h() == null || entry.l() == null || entry.c() == null || entry.v() == null) {
            return;
        }
        listener.onUpdate(HyperliquidCandleSource.toCandle(market, Timeframe.M5, entry));
    }

    private final class SocketListener implements WebSocket.Listener {
        private final long attempt;
        private final StringBuilder partial = new StringBuilder();

        private SocketListener(long attempt) {
            this.attempt = attempt;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                try {
                    handle(text);
                } catch (RuntimeException e) {
                    log.error("Blad przy obsludze wiadomosci strumienia swiec: {}", e.toString(), e);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            dropped(attempt, "serwer zamknal polaczenie (" + statusCode + " " + reason + ")");
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            dropped(attempt, error.toString());
        }
    }
}
