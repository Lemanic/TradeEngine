package pl.tradeengine.adapter.inbound.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.candle.MutableClock;
import pl.tradeengine.application.service.pairstop.FakePairPositionSource;
import pl.tradeengine.application.service.pairstop.InMemoryPairStopRepository;
import pl.tradeengine.application.service.pairstop.PairStopService;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pairstop.PairLeg;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Parsowanie {@code /sl} i przyciski — na prawdziwym serwisie nad fake'ami, jak alerty cenowe. */
class PairStopCommandsTest {

    private static final Market ETH = new Market("ETH", new Symbol("ETHUSD"), BigDecimal.ONE);
    private static final Market BTC = new Market("BTC", new Symbol("BTCUSD"), BigDecimal.ONE);
    private static final Instant NOW = Instant.parse("2026-12-19T12:00:30Z");

    private InMemoryPairStopRepository repository;
    private FakePairPositionSource positions;
    private PairStopService service;
    private PairStopCommands command;

    @BeforeEach
    void setUp() {
        repository = new InMemoryPairStopRepository();
        positions = new FakePairPositionSource();
        positions.set(new PairLeg("ETH", new BigDecimal("0.5"), new BigDecimal("2000"), new BigDecimal("29.9")),
                new PairLeg("BTC", new BigDecimal("-0.01"), new BigDecimal("100000"), new BigDecimal("0.05")));
        service = new PairStopService(repository, positions, new FakeNotificationPublisher(), List.of(ETH, BTC),
                new MutableClock(NOW), Duration.ofSeconds(60), Duration.ofMinutes(5), Duration.ofSeconds(30));
        command = new PairStopCommands(service);
        price(ETH, "2060");
        price(BTC, "100000");
    }

    private void price(Market market, String close) {
        BigDecimal price = new BigDecimal(close);
        service.onLiveUpdate(new Candle(market.symbol(), Timeframe.M5, Instant.parse("2026-12-19T12:00:00Z"),
                price, price, price, price, BigDecimal.ONE));
    }

    private Optional<BotReply> reply(String text) {
        return command.handle(text);
    }

    private String text(String text) {
        return reply(text).orElseThrow().text();
    }

    @Test
    void otherCommandsAreNotOurs() {
        assertThat(reply("/alert btc 45123")).isEmpty();
        assertThat(reply("/slx -10")).isEmpty();
    }

    @Test
    void aNumberWithoutASignIsRefused_withAHint() {
        assertThat(text("/sl 10")).isEqualTo("⚠️ Podaj znak: /sl -10 = stop na stracie 10 $, /sl +10 = stop w zysku.");
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void createsWithAMinus_andShowsTheButtons() {
        BotReply reply = reply("/sl -10").orElseThrow();

        assertThat(reply.text()).isEqualTo("""
                🛡 SL pary ETH/BTC: −10 $
                   long ETH 0,5 · short BTC 0,01
                   wynik teraz: +30 $ · do stopu: 40 $
                   Przy stopie przyjdzie alert — aplikacja niczego nie zamyka (etap 0).""");
        assertThat(reply.buttons()).extracting(BotReply.Button::data).containsExactly("ps:be", "ps:off");
    }

    @Test
    void theSameCommandMovesAnExistingStop() {
        text("/sl -10");

        assertThat(text("/sl +0,5")).isEqualTo("""
                🔒 SL pary ETH/BTC przesunięty: −10 $ → +0,50 $
                   wynik teraz: +30 $ · do stopu: 29,50 $""");
        assertThat(repository.findActive().orElseThrow().level()).isEqualByComparingTo("0.5");
    }

    @Test
    void acceptsTheTypographicMinus_andTheBotNameSuffix() {
        text("/SL@TradeEngineBot −10");

        assertThat(repository.findActive().orElseThrow().level()).isEqualByComparingTo("-10");
    }

    @Test
    void breakEvenIsZero() {
        text("/sl -10");

        assertThat(text("/sl be")).contains("−10 $ → 0 $");
    }

    @Test
    void wideningCarriesAWarning() {
        text("/sl -10");

        assertThat(text("/sl -20")).endsWith("⚠️ Stop poszerzony — ryzyko jest teraz większe niż było.");
    }

    @Test
    void offRemovesTheStop() {
        text("/sl -10");

        assertThat(text("/sl off")).isEqualTo("❌ SL pary ETH/BTC (−10 $) usunięty · wynik +30 $.");
        assertThat(text("/sl off")).isEqualTo("Brak aktywnego SL pary.");
    }

    @Test
    void statusWithAndWithoutAStop() {
        assertThat(text("/sl")).isEqualTo("""
                Brak aktywnego SL pary.
                Na subkoncie: long ETH 0,5 · short BTC 0,01 · wynik +30 $ · ratio 0,0206
                   giełda: +29,95 $ (po cenie mark; stop liczy z ostatniej transakcji)
                Ustaw: /sl -10""");

        text("/sl -10");
        BotReply status = reply("/sl").orElseThrow();
        assertThat(status.text()).isEqualTo("""
                ETH/BTC · wynik +30 $ · stop −10 $ · do stopu 40 $
                   long ETH 0,5 · short BTC 0,01 · ratio 0,0206
                   giełda: +29,95 $ (po cenie mark; stop liczy z ostatniej transakcji)""");
        assertThat(status.buttons()).hasSize(2);
    }

    @Test
    void garbageAndTooManyDecimalsAreRefused() {
        assertThat(text("/sl abc")).startsWith("⚠️ Nie rozumiem „abc”.");
        assertThat(text("/sl -10.123")).startsWith("⚠️ Nie rozumiem");
        assertThat(text("/sl -10 extra")).startsWith("Użycie:");
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void anUnreadableSubaccountChangesNothing() {
        positions.failing();

        assertThat(text("/sl -10")).startsWith("❌ Nie mogę odczytać pozycji subkonta");
        assertThat(text("/sl")).startsWith("❌ Nie mogę odczytać pozycji subkonta");
    }

    @Test
    void buttonsMoveToBreakEvenAndCancel() {
        text("/sl -10");

        CallbackAnswer be = command.handleCallback("ps:be").orElseThrow();
        assertThat(be.edit().orElseThrow().text()).contains("→ 0 $");
        assertThat(repository.findActive().orElseThrow().level()).isEqualByComparingTo("0");

        CallbackAnswer off = command.handleCallback("ps:off").orElseThrow();
        assertThat(off.toast()).isEqualTo("SL pary usunięty");
        assertThat(off.edit().orElseThrow().buttons()).isEmpty();
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void foreignAndUnknownButtons() {
        assertThat(command.handleCallback("pa:del:12")).isEmpty();
        assertThat(command.handleCallback("ps:nope").orElseThrow().toast()).isEqualTo("Nieznany przycisk");
    }
}
