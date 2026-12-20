package pl.tradeengine.tools;

import ch.qos.logback.classic.Level;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import pl.tradeengine.adapter.inbound.telegram.BotReply;
import pl.tradeengine.adapter.inbound.telegram.PairStopCommands;
import pl.tradeengine.adapter.outbound.hyperliquid.AgentKey;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidClient;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidPairCloser;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidPairPositionSource;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidSigner;
import pl.tradeengine.application.service.pairstop.InMemoryPairStopRepository;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.port.pairstop.PairCloser;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * SL pary na <b>testnecie</b> z terminala zamiast Telegrama — ten sam kod co w aplikacji: {@link PairStopService}
 * (odczyt pozycji co 5 s), {@link PairStopCommands} (parsowanie {@code /sl}) i {@link HyperliquidPairCloser}
 * (zamykanie zleceniami). Inne są tylko trzy rzeczy: ceny to {@code allMids} testnetu co 2 s zamiast strumienia
 * świec z mainnetu (testnet ma własne ceny), stop żyje w pamięci (bez bazy) i wiadomości idą na ekran.
 *
 * <p>Uruchomienie: {@code scripts/pairs/testnet-sl.sh} (opcja {@code --alert-only} = bez zamykania). Klucz agenta i
 * konto z {@code config/hl-testnet.env} (git-ignored): {@code HL_TESTNET_AGENT_KEY}, {@code HL_TESTNET_MASTER}.
 * Tylko testnet: adres giełdy jest tu stały, więc tym narzędziem nie da się złożyć zlecenia na prawdziwym koncie.
 */
public final class TestnetPairStopConsole {

    private static final String TESTNET = "https://api.hyperliquid-testnet.xyz";
    private static final String ENV_FILE = "config/hl-testnet.env";
    private static final Duration PRICE_EVERY = Duration.ofSeconds(2);

    private static final String HELP = """
            Komendy (jak w Telegramie):
              /sl -1      załóż stop na −1 $ albo przesuń istniejący
              /sl +0.5    stop w zysku
              /sl be      stop na zero
              /sl         stan: wynik, stop, odległość, nogi, wynik giełdy
              /sl off     usuń stop
              be | off    przyciski 🔒 BE i ❌ Anuluj
              help        ta lista
              quit        koniec (Ctrl+D też)""";

    private TestnetPairStopConsole() {
    }

    public static void main(String[] args) throws Exception {
        quietLogs();
        boolean alertOnly = java.util.Arrays.asList(args).contains("--alert-only");
        Properties env = new Properties();
        Path envFile = Path.of(ENV_FILE);
        if (!Files.exists(envFile)) {
            System.err.println("Brak " + ENV_FILE + " z HL_TESTNET_AGENT_KEY i HL_TESTNET_MASTER.");
            System.exit(1);
        }
        try (var reader = Files.newBufferedReader(envFile)) {
            env.load(reader);
        }
        String account = env.getProperty("HL_TESTNET_MASTER", "").strip();
        AgentKey key = AgentKey.fromConfig(env.getProperty("HL_TESTNET_AGENT_KEY")).orElseThrow(
                () -> new IllegalStateException("Brak HL_TESTNET_AGENT_KEY w " + ENV_FILE));

        SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
        http.setConnectTimeout(Duration.ofSeconds(3));
        http.setReadTimeout(Duration.ofSeconds(10));
        RestClient rest = RestClient.builder().requestFactory(http).build();
        HyperliquidClient client = new HyperliquidClient(rest);
        HyperliquidPairPositionSource positions = new HyperliquidPairPositionSource(client, TESTNET, account);
        PairCloser closer = alertOnly ? null : new HyperliquidPairCloser(client,
                new HyperliquidExchange(rest, TESTNET, new HyperliquidSigner(key, false), System::currentTimeMillis),
                positions, TESTNET, account, null, new BigDecimal("0.01"), System::currentTimeMillis);

        Map<String, Market> markets = client.perpMeta(TESTNET).universe().stream()
                .filter(asset -> !Boolean.TRUE.equals(asset.isDelisted()))
                .collect(Collectors.toMap(asset -> asset.name(),
                        asset -> new Market(asset.name(), new Symbol(asset.name()), BigDecimal.ONE), (a, b) -> a));
        PairStopService service = new PairStopService(new InMemoryPairStopRepository(), positions,
                text -> print("📩 " + text.replace("\n", "\n   ")), java.util.List.copyOf(markets.values()),
                Clock.systemUTC(), Duration.ofSeconds(60), Duration.ofMinutes(5), Duration.ofSeconds(5),
                closer, Runnable::run);
        PairStopCommands commands = new PairStopCommands(service);

        feedPrices(client, service, markets);
        service.start();
        print("TESTNET · konto " + shortAddress(account) + " · agent " + shortAddress(key.address()) + " · "
                + (alertOnly ? "TYLKO ALERT" : "ZAMYKA PARĘ (IOC reduce-only, poślizg 1%)")
                + " · pozycje co 5 s, ceny co 2 s\n" + HELP);

        AtomicBoolean running = new AtomicBoolean(true);
        Thread prices = new Thread(() -> {
            while (running.get()) {
                try {
                    feedPrices(client, service, markets);
                    Thread.sleep(PRICE_EVERY);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    print("⚠️ ceny testnetu: " + e.getMessage());
                }
            }
        }, "testnet-prices");
        prices.setDaemon(true);
        prices.start();

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            String command = line.strip();
            if (command.isEmpty()) {
                continue;
            }
            if (command.equals("quit") || command.equals("exit")) {
                break;
            }
            if (command.equals("help")) {
                print(HELP);
                continue;
            }
            try {
                if (command.equals("be") || command.equals("off")) {
                    commands.handleCallback("ps:" + command).ifPresentOrElse(
                            answer -> print("[" + answer.toast() + "]" + answer.edit().map(e -> "\n" + render(e)).orElse("")),
                            () -> print("(przycisk nieznany)"));
                } else {
                    commands.handle(command).ifPresentOrElse(reply -> print(render(reply)),
                            () -> print("To nie komenda SL — wpisz help."));
                }
            } catch (RuntimeException e) {
                print("❌ " + e.getMessage());
            }
        }
        running.set(false);
        service.stop();
        print("Koniec. Stop żył tylko w pamięci — pozycje na testnecie zostają, jak są.");
    }

    private static void feedPrices(HyperliquidClient client, PairStopService service, Map<String, Market> markets) {
        Instant bucket = Instant.now().truncatedTo(ChronoUnit.HOURS);
        client.allMids(TESTNET).forEach((coin, mid) -> {
            Market market = markets.get(coin);
            if (market != null) {
                BigDecimal price = new BigDecimal(mid);
                service.onLiveUpdate(new Candle(market.symbol(), Timeframe.M5, bucket, price, price, price, price, BigDecimal.ONE));
            }
        });
    }

    private static String render(BotReply reply) {
        String buttons = reply.buttons().stream().map(BotReply.Button::label).collect(Collectors.joining("  "));
        return reply.text() + (buttons.isEmpty() ? "" : "\n   [" + buttons + "]  ← wpisz: be | off");
    }

    private static String shortAddress(String address) {
        return address.length() > 10 ? address.substring(0, 6) + "…" + address.substring(address.length() - 4) : address;
    }

    private static synchronized void print(String text) {
        System.out.println(LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + text);
    }

    /** Biblioteki HTTP na DEBUG zasypałyby terminal; zostają ostrzeżenia, w tym „SL pary WYZWOLONY”. */
    private static void quietLogs() {
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(Level.WARN);
    }
}
