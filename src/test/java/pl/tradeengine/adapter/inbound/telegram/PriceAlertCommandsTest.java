package pl.tradeengine.adapter.inbound.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.candle.MutableClock;
import pl.tradeengine.application.service.pricealert.InMemoryPriceAlertRepository;
import pl.tradeengine.application.service.pricealert.PriceAlertService;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pricealert.PriceAlert;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Przez prawdziwy serwis — sprawdza, co z wpisanego tekstu trafia do zapisanego alertu. */
class PriceAlertCommandsTest {

    private static final Market BTC = new Market("BTC", new Symbol("BTCUSD"), BigDecimal.ONE);
    private static final Market PEPE = new Market("kPEPE", new Symbol("PEPEUSD"), new BigDecimal("0.001"));
    private static final Instant NOW = Instant.parse("2026-12-08T12:02:00Z");

    private InMemoryPriceAlertRepository repository;
    private PriceAlertCommands command;

    @BeforeEach
    void setUp() {
        repository = new InMemoryPriceAlertRepository();
        PriceAlertService service = new PriceAlertService(repository, new FakeNotificationPublisher(),
                List.of(BTC, PEPE), new MutableClock(NOW));
        service.onLiveUpdate(live(BTC, "46870"));
        service.onLiveUpdate(live(PEPE, "0.0000042"));
        command = new PriceAlertCommands(service);
    }

    private static Candle live(Market market, String price) {
        BigDecimal p = new BigDecimal(price);
        return new Candle(market.symbol(), Timeframe.M5, Instant.parse("2026-12-08T12:00:00Z"), p, p, p, p,
                BigDecimal.ONE);
    }

    /** Tekst odpowiedzi — przyciski sprawdzają osobne testy. */
    private Optional<String> handle(String text) {
        return command.handle(text).map(BotReply::text);
    }

    private PriceAlert stored() {
        assertThat(repository.findActive()).hasSize(1);
        return repository.findActive().get(0);
    }

    @Test
    void marketPriceAndTheRestAsTheNote() {
        Optional<String> reply = handle("/alert btc 45123 dobijamy h1 fvg");

        assertThat(reply).hasValueSatisfying(text -> assertThat(text).startsWith("🔔 Alert #1 ustawiony"));
        assertThat(stored().symbol()).isEqualTo(BTC.symbol());
        assertThat(stored().target()).isEqualByComparingTo("45123");
        assertThat(stored().note()).isEqualTo("dobijamy h1 fvg");
    }

    @Test
    void theNoteIsOptional() {
        handle("/alert btc 45123");

        assertThat(stored().note()).isEmpty();
    }

    @Test
    void aDecimalPointOrAComma() {
        handle("/alert btc 45123.5");
        handle("/alert btc 45123,5");

        assertThat(repository.findActive()).extracting(PriceAlert::target)
                .allSatisfy(target -> assertThat(target).isEqualByComparingTo("45123.5"));
    }

    @Test
    void thousandsSeparatedBySpaces_andTheNoteAfterThem() {
        handle("/alert btc 45 123,5 h1 fvg");

        assertThat(stored().target()).isEqualByComparingTo("45123.5");
        assertThat(stored().note()).isEqualTo("h1 fvg");
    }

    @Test
    void aNumberInTheNoteThatIsNotAThreeDigitGroupStaysInTheNote() {
        handle("/alert btc 45123 400 to cel");

        // 45123 nie jest grupą 1-3 cyfr, więc nic się do niej nie dokleja.
        assertThat(stored().target()).isEqualByComparingTo("45123");
        assertThat(stored().note()).isEqualTo("400 to cel");
    }

    @Test
    void manyDecimalPlacesAreKeptExactly() {
        handle("/alert pepe 0,0000041");

        assertThat(stored().target()).isEqualByComparingTo("0.0000041");
        assertThat(stored().target().scale()).isEqualTo(7);
    }

    @Test
    void eighteenDecimalPlacesFit_nineteenDoNot() {
        assertThat(handle("/alert pepe 0.000004100000000001")).hasValueSatisfying(
                text -> assertThat(text).startsWith("🔔"));
        assertThat(handle("/alert pepe 0.0000041000000000001")).hasValueSatisfying(
                text -> assertThat(text).contains("18 miejsc"));
    }

    @Test
    void theBotNameSuffixAndUpperCaseAreAccepted() {
        handle("/ALERT@TradeEngineBot BTC 45123");

        assertThat(stored().target()).isEqualByComparingTo("45123");
    }

    @Test
    void otherTextIsNotThisCommand() {
        assertThat(handle("cześć")).isEmpty();
        assertThat(handle("/alertx btc 45123")).isEmpty();
        assertThat(handle("/start")).isEmpty();
        assertThat(handle("   ")).isEmpty();
    }

    @Test
    void tooFewWordsGetTheUsage() {
        assertThat(handle("/alert")).contains(PriceAlertCommands.USAGE);
        assertThat(handle("/alert btc")).contains(PriceAlertCommands.USAGE);
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void aPriceThatIsNotANumber() {
        assertThat(handle("/alert btc 45k")).hasValueSatisfying(
                text -> assertThat(text).startsWith("⚠️ Nie rozumiem ceny „45k”"));
        assertThat(handle("/alert btc 45.123.5")).hasValueSatisfying(
                text -> assertThat(text).startsWith("⚠️ Nie rozumiem ceny"));
        assertThat(handle("/alert btc -5")).hasValueSatisfying(
                text -> assertThat(text).startsWith("⚠️ Nie rozumiem ceny"));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void zeroIsRefused() {
        assertThat(handle("/alert btc 0")).contains("⚠️ Cena musi być większa od zera.");
    }

    @Test
    void aNoteOfFiveHundredCharactersFits_oneMoreDoesNot() {
        assertThat(handle("/alert btc 45123 " + "x".repeat(500))).hasValueSatisfying(
                text -> assertThat(text).startsWith("🔔"));
        assertThat(handle("/alert btc 45123 " + "x".repeat(501))).hasValueSatisfying(
                text -> assertThat(text).contains("501 znaków"));
        assertThat(repository.findActive()).hasSize(1);
    }

    @Test
    void aCommaTakenForAThousandsSeparatorIsCaughtAsAnImplausibleLevel() {
        assertThat(handle("/alert btc 45,123")).hasValueSatisfying(
                text -> assertThat(text).contains("literówka"));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void aStorageFailureAnswersInsteadOfStayingSilent() {
        PriceAlertService failing = new PriceAlertService(new InMemoryPriceAlertRepository() {
            @Override
            public PriceAlert create(Symbol symbol, Symbol quote, BigDecimal target,
                                     pl.tradeengine.domain.model.pricealert.PriceAlertDirection direction,
                                     String note, BigDecimal referencePrice, Instant createdAt) {
                throw new IllegalStateException("baza niedostepna");
            }
        }, new FakeNotificationPublisher(), List.of(BTC), new MutableClock(NOW));
        failing.onLiveUpdate(live(BTC, "46870"));

        assertThat(new PriceAlertCommands(failing).handle("/alert btc 45123").map(BotReply::text))
                .hasValueSatisfying(text -> assertThat(text).startsWith("❌"));
    }

    // --- /alerts i /del --------------------------------------------------------------------------

    @Test
    void alertsListsWhatIsActive() {
        handle("/alert btc 45123 dobijamy");
        handle("/alert pepe 0.0000041");

        assertThat(handle("/alerts")).hasValueSatisfying(text -> assertThat(text)
                .startsWith("Aktywne alerty (2):")
                .contains("#1 BTC ↓ 45123", "„dobijamy”", "#2 PEPE ↓ 0.0000041"));
        assertThat(handle("/Alerts@TradeEngineBot")).hasValueSatisfying(
                text -> assertThat(text).startsWith("Aktywne alerty (2):"));
    }

    @Test
    void alertsWhenThereAreNone() {
        assertThat(handle("/alerts")).contains("Brak aktywnych alertów.");
    }

    @Test
    void delCancelsByNumber_withOrWithoutTheHash() {
        handle("/alert btc 45123");
        handle("/alert btc 45000");

        assertThat(handle("/del 1")).hasValueSatisfying(text -> assertThat(text).startsWith("🚫 Alert #1 anulowany"));
        assertThat(handle("/del #2")).hasValueSatisfying(text -> assertThat(text).startsWith("🚫 Alert #2 anulowany"));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void delTakesSeveralNumbers_andAnswersForEach() {
        handle("/alert btc 45123");
        handle("/alert btc 45000");

        assertThat(handle("/del 1 99 2 1")).hasValueSatisfying(text -> assertThat(text.split("\\n"))
                .containsExactly("🚫 Alert #1 anulowany — BTC ↓ 45123", "❓ Nie ma alertu #99.",
                        "🚫 Alert #2 anulowany — BTC ↓ 45000"));
    }

    @Test
    void delWithoutANumberGetsTheUsage() {
        assertThat(handle("/del")).contains(PriceAlertCommands.DELETE_USAGE);
    }

    @Test
    void oneMalformedNumberCancelsNothing() {
        handle("/alert btc 45123");

        assertThat(handle("/del 1 abc")).hasValueSatisfying(
                text -> assertThat(text).startsWith("⚠️ Nie rozumiem numeru „abc”"));
        assertThat(handle("/del -1")).hasValueSatisfying(
                text -> assertThat(text).startsWith("⚠️ Nie rozumiem numeru"));
        assertThat(repository.findActive()).hasSize(1);
    }

    @Test
    void twentyNumbersAtOnceAreAccepted_twentyOneAreNot() {
        String twenty = String.join(" ", java.util.stream.IntStream.rangeClosed(1, 20).mapToObj(String::valueOf).toList());

        assertThat(handle("/del " + twenty)).hasValueSatisfying(
                text -> assertThat(text.split("\\n")).hasSize(20));
        assertThat(handle("/del " + twenty + " 21")).contains("⚠️ Najwyżej 20 numerów naraz.");
    }

    // --- przyciski -------------------------------------------------------------------------------

    @Test
    void theConfirmationCarriesACancelButton_otherRepliesDoNot() {
        BotReply created = command.handle("/alert btc 45123").orElseThrow();

        assertThat(created.buttons()).containsExactly(new BotReply.Button("❌ Anuluj #1", "pa:del:1"));
        assertThat(command.handle("/alert btc 46870").orElseThrow().buttons()).as("cena na poziomie").isEmpty();
        assertThat(command.handle("/alert btc").orElseThrow().buttons()).isEmpty();
        assertThat(command.handle("/del 1").orElseThrow().buttons()).isEmpty();
    }

    @Test
    void theListHasAButtonUnderEveryAlert() {
        command.handle("/alert btc 45123");
        command.handle("/alert pepe 0.0000041");

        assertThat(command.handle("/alerts").orElseThrow().buttons()).containsExactly(
                new BotReply.Button("❌ #1 BTC ↓ 45123", "pa:list-del:1"),
                new BotReply.Button("❌ #2 PEPE ↓ 0.0000041", "pa:list-del:2"));
        assertThat(command.handle("/del 1 2").orElseThrow().text()).contains("#1", "#2");
        assertThat(command.handle("/alerts").orElseThrow().buttons()).isEmpty();
    }

    @Test
    void theButtonUnderTheConfirmationCancels_andTurnsItIntoCancelledWithoutAButton() {
        command.handle("/alert btc 45123 dobijamy");

        CallbackAnswer answer = command.handleCallback("pa:del:1").orElseThrow();

        assertThat(answer.toast()).isEqualTo("Anulowano #1");
        assertThat(answer.edit()).contains(BotReply.text("🚫 Alert #1 anulowany — BTC ↓ 45123 „dobijamy”"));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void theButtonOnTheListCancels_andRefreshesTheList() {
        command.handle("/alert btc 45123");
        command.handle("/alert btc 45000");

        CallbackAnswer answer = command.handleCallback("pa:list-del:1").orElseThrow();

        assertThat(answer.toast()).isEqualTo("Anulowano #1");
        BotReply list = answer.edit().orElseThrow();
        assertThat(list.text()).startsWith("Aktywne alerty (1):").contains("#2 BTC").doesNotContain("#1 BTC");
        assertThat(list.buttons()).extracting(BotReply.Button::data).containsExactly("pa:list-del:2");
    }

    @Test
    void anOldButtonOfAnAlertThatIsGoneSaysWhy_andDisappears() {
        command.handle("/alert btc 45123");
        command.handleCallback("pa:del:1");

        CallbackAnswer again = command.handleCallback("pa:del:1").orElseThrow();

        assertThat(again.toast()).isEqualTo("#1 był już anulowany");
        assertThat(again.edit()).hasValueSatisfying(edit -> assertThat(edit.buttons()).isEmpty());
        assertThat(command.handleCallback("pa:del:99").orElseThrow().toast()).isEqualTo("Nie ma alertu #99");
    }

    @Test
    void someoneElsesButtonIsNotOurs_aMalformedOneOfOursIsAnswered() {
        assertThat(command.handleCallback("other:1")).isEmpty();
        assertThat(command.handleCallback("pa:del:abc")).hasValueSatisfying(answer -> {
            assertThat(answer.toast()).isEqualTo("Nieznany przycisk");
            assertThat(answer.edit()).isEmpty();
        });
        assertThat(command.handleCallback("pa:unknown:1")).hasValueSatisfying(
                answer -> assertThat(answer.toast()).isEqualTo("Nieznany przycisk"));
    }

    @Test
    void aStorageFailureOnTheButtonKeepsTheButton() {
        PriceAlertService failing = new PriceAlertService(new InMemoryPriceAlertRepository() {
            @Override
            public void markCancelled(long id, Instant cancelledAt) {
                throw new IllegalStateException("baza niedostepna");
            }
        }, new FakeNotificationPublisher(), List.of(BTC), new MutableClock(NOW));
        failing.onLiveUpdate(live(BTC, "46870"));
        PriceAlertCommands commands = new PriceAlertCommands(failing);
        commands.handle("/alert btc 45123");

        assertThat(commands.handleCallback("pa:del:1")).hasValueSatisfying(answer -> {
            assertThat(answer.toast()).startsWith("Błąd anulowania #1");
            assertThat(answer.edit()).isEmpty();
        });
    }

    // --- ratio -----------------------------------------------------------------------------------

    @Test
    void twoMarketsWithASlashAreARatio() {
        BotReply reply = command.handle("/alert btc/pepe 12000000000,5 wybicie z range").orElseThrow();

        assertThat(reply.text()).startsWith("🔔 Alert #1 ustawiony\nBTC/PEPE ↑ 12000000000.5");
        assertThat(reply.buttons()).containsExactly(new BotReply.Button("❌ Anuluj #1", "pa:del:1"));
        assertThat(stored().symbol()).isEqualTo(BTC.symbol());
        assertThat(stored().quote()).isEqualTo(PEPE.symbol());
        assertThat(stored().note()).isEqualTo("wybicie z range");
        assertThat(command.handle("/alerts").orElseThrow().buttons())
                .containsExactly(new BotReply.Button("❌ #1 BTC/PEPE ↑ 12000000000.5", "pa:list-del:1"));
    }

    @Test
    void aPlainAlertHasNoSecondMarket() {
        handle("/alert btc 45123");

        assertThat(stored().isRatio()).isFalse();
    }
}
