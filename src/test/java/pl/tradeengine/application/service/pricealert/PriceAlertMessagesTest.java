package pl.tradeengine.application.service.pricealert;

import org.junit.jupiter.api.Test;
import pl.tradeengine.application.service.pricealert.PriceAlertService.ActiveAlert;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyCancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyThere;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyTriggered;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Cancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Created;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Implausible;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NoPrice;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NotFound;
import pl.tradeengine.application.service.pricealert.PriceAlertService.UnknownMarket;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.pricealert.PriceAlert;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PriceAlertMessagesTest {

    private static final Instant CREATED = Instant.parse("2026-12-08T12:02:00Z");

    private static PriceAlert alert(String note) {
        return new PriceAlert(12, new Symbol("BTCUSD"), new BigDecimal("45123"), PriceAlertDirection.BELOW, note,
                new BigDecimal("46870.0"), CREATED);
    }

    @Test
    void confirmation() {
        String reply = PriceAlertMessages.reply(new Created(alert("dobijamy h1 fvg"), "BTC", Duration.ofSeconds(3)));

        assertThat(reply).isEqualTo("""
                🔔 Alert #12 ustawiony
                BTC ↓ 45123 (teraz 46870, -3,73%)
                „dobijamy h1 fvg”""");
    }

    @Test
    void confirmationWithoutANote_andWithAnOlderPrice() {
        String reply = PriceAlertMessages.reply(new Created(alert(""), "BTC", Duration.ofMinutes(7)));

        assertThat(reply).isEqualTo("""
                🔔 Alert #12 ustawiony
                BTC ↓ 45123 (teraz 46870, -3,73%, cena sprzed 7 min)""");
    }

    @Test
    void triggered() {
        String message = PriceAlertMessages.triggered(alert("dobijamy h1 fvg"), "BTC", new BigDecimal("45098.5"),
                CREATED.plus(Duration.ofDays(3)), null);

        assertThat(message).isEqualTo("""
                🎯 BTC dotknął 45123 ↓
                „dobijamy h1 fvg”
                cena: 45098.5 · ustawiony 3 d temu""");
    }

    @Test
    void triggeredLate() {
        String message = PriceAlertMessages.triggered(alert(""), "BTC", new BigDecimal("45100"),
                CREATED.plus(Duration.ofMinutes(90)), Instant.parse("2026-12-08T12:35:00Z"));

        assertThat(message).isEqualTo("""
                🎯 BTC dotknął 45123 ↓
                cena: 45100 · ustawiony 1 h temu
                ⚠️ wykryte z opóźnieniem — świeca 2026-12-08 12:35 UTC""");
    }

    @Test
    void refusals() {
        assertThat(PriceAlertMessages.reply(new UnknownMarket("xrp", Set.of("BTC"))))
                .isEqualTo("❓ Nie znam rynku „xrp”.\nZnane: BTC");
        assertThat(PriceAlertMessages.reply(new NoPrice("BTC"))).startsWith("⚠️ Brak świeżej ceny BTC");
        assertThat(PriceAlertMessages.reply(new AlreadyThere("BTC", new BigDecimal("99.0"))))
                .startsWith("ℹ️ BTC stoi dokładnie na 99 ");
        assertThat(PriceAlertMessages.reply(new Implausible("PEPE", new BigDecimal("4.1"), new BigDecimal("0.0000041"))))
                .contains("poziom 4.1 jest ponad 10× od ceny 0.0000041");
    }

    @Test
    void distanceKeepsTheSignAndAPolishComma() {
        assertThat(PriceAlertMessages.distance(new BigDecimal("105"), new BigDecimal("100"))).isEqualTo("+5,00%");
        assertThat(PriceAlertMessages.distance(new BigDecimal("0.0000041"), new BigDecimal("0.0000042")))
                .isEqualTo("-2,38%");
    }

    @Test
    void agoNeverSaysZeroMinutes() {
        assertThat(PriceAlertMessages.ago(Duration.ofSeconds(20))).isEqualTo("1 min temu");
        assertThat(PriceAlertMessages.ago(Duration.ofMinutes(59))).isEqualTo("59 min temu");
        assertThat(PriceAlertMessages.ago(Duration.ofMinutes(60))).isEqualTo("1 h temu");
    }

    private static PriceAlert alert(long id, String target, PriceAlertDirection direction, String note) {
        return new PriceAlert(id, new Symbol("BTCUSD"), new BigDecimal(target), direction, note,
                new BigDecimal("46870"), CREATED);
    }

    @Test
    void list() {
        String message = PriceAlertMessages.list(List.of(
                new ActiveAlert(alert(12, "45123", PriceAlertDirection.BELOW, "dobijamy h1 fvg"), "BTC",
                        Optional.of(new BigDecimal("46870"))),
                new ActiveAlert(alert(14, "4200", PriceAlertDirection.ABOVE, ""), "ETH", Optional.empty()))).text();

        assertThat(message).isEqualTo("""
                Aktywne alerty (2):
                #12 BTC ↓ 45123 (-3,73%) „dobijamy h1 fvg”
                #14 ETH ↑ 4200
                Usuń: /del <numer> albo przyciskiem""");
    }

    @Test
    void anEmptyList() {
        assertThat(PriceAlertMessages.list(List.of()).text()).isEqualTo("Brak aktywnych alertów.");
    }

    @Test
    void aLongNoteIsShortenedOnTheList() {
        String note = "x".repeat(PriceAlertMessages.LIST_NOTE_LENGTH + 1);
        String message = PriceAlertMessages.list(List.of(
                new ActiveAlert(alert(1, "1", PriceAlertDirection.BELOW, note), "BTC", Optional.empty()))).text();

        assertThat(message).contains("„" + "x".repeat(PriceAlertMessages.LIST_NOTE_LENGTH) + "…”");
    }

    @Test
    void aListTooLongForOneMessageEndsWithHowManyAreLeft() {
        ActiveAlert one = new ActiveAlert(alert(1, "45123", PriceAlertDirection.BELOW, "n".repeat(500)), "BTC",
                Optional.empty());
        List<ActiveAlert> many = Collections.nCopies(200, one);

        PriceAlertMessages.AlertList list = PriceAlertMessages.list(many);
        String message = list.text();

        assertThat(message.length()).isLessThanOrEqualTo(PriceAlertMessages.MAX_MESSAGE_LENGTH);
        assertThat(message).containsPattern("\\n… i jeszcze \\d+$");
        int shown = message.split("\\n#").length - 1;
        assertThat(message).endsWith("… i jeszcze " + (200 - shown));
        assertThat(list.shown()).as("przyciski tylko pod tym, co widać").hasSize(shown);
    }

    @Test
    void cancelReplies() {
        assertThat(PriceAlertMessages.cancelled(new Cancelled(alert(12, "45123", PriceAlertDirection.BELOW,
                "dobijamy"), "BTC"))).isEqualTo("🚫 Alert #12 anulowany — BTC ↓ 45123 „dobijamy”");
        assertThat(PriceAlertMessages.cancelled(new Cancelled(alert(12, "45123", PriceAlertDirection.BELOW, ""),
                "BTC"))).isEqualTo("🚫 Alert #12 anulowany — BTC ↓ 45123");
        assertThat(PriceAlertMessages.cancelled(new NotFound(99))).isEqualTo("❓ Nie ma alertu #99.");
        assertThat(PriceAlertMessages.cancelled(new AlreadyTriggered(12, Instant.parse("2026-12-08T14:05:00Z"))))
                .isEqualTo("ℹ️ Alert #12 już odpalił (2026-12-08 14:05 UTC).");
        assertThat(PriceAlertMessages.cancelled(new AlreadyCancelled(12))).isEqualTo("ℹ️ Alert #12 był już anulowany.");
    }

    private static PriceAlert ratioAlert(String note) {
        return new PriceAlert(7, new Symbol("TAOBUSD"), new Symbol("BTCUSD"), new BigDecimal("0.0035"),
                PriceAlertDirection.BELOW, note, new BigDecimal("0.003641234567890123"), CREATED);
    }

    @Test
    void aRatioIsShownWithSixSignificantDigits() {
        assertThat(PriceAlertMessages.reply(new Created(ratioAlert("wybicie"), "TAO/BTC", Duration.ofSeconds(3))))
                .isEqualTo("""
                        🔔 Alert #7 ustawiony
                        TAO/BTC ↓ 0.0035 (teraz 0.00364123, -3,88%)
                        „wybicie”""");
        assertThat(PriceAlertMessages.triggered(ratioAlert(""), "TAO/BTC", new BigDecimal("0.003498765432109876"),
                CREATED.plus(Duration.ofHours(2)), null)).isEqualTo("""
                🎯 TAO/BTC dotknął 0.0035 ↓
                ratio: 0.00349877 · ustawiony 2 h temu""");
    }

    @Test
    void theListShowsTheCurrentRatio_becauseNoChartDoes() {
        String list = PriceAlertMessages.list(List.of(new ActiveAlert(ratioAlert(""), "TAO/BTC",
                Optional.of(new BigDecimal("0.003641234567890123"))))).text();

        assertThat(list).contains("#7 TAO/BTC ↓ 0.0035 (teraz 0.00364123, -3,88%)");
    }

    @Test
    void aRatioOfAMarketToItself() {
        assertThat(PriceAlertMessages.reply(new PriceAlertService.SameMarket("BTC"))).startsWith("⚠️ Ratio BTC do samego siebie");
    }
}
