package pl.tradeengine.application.service.pricealert;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.candle.MutableClock;
import pl.tradeengine.application.service.pricealert.PriceAlertService.ActiveAlert;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyCancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyThere;
import pl.tradeengine.application.service.pricealert.PriceAlertService.AlreadyTriggered;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Cancelled;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Created;
import pl.tradeengine.application.service.pricealert.PriceAlertService.CreateResult;
import pl.tradeengine.application.service.pricealert.PriceAlertService.Implausible;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NoPrice;
import pl.tradeengine.application.service.pricealert.PriceAlertService.NotFound;
import pl.tradeengine.application.service.pricealert.PriceAlertService.UnknownMarket;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pricealert.PriceAlertDirection;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

class PriceAlertServiceTest {

    private static final Market BTC = new Market("BTC", new Symbol("BTCUSD"), BigDecimal.ONE);
    private static final Market PEPE = new Market("kPEPE", new Symbol("PEPEUSD"), new BigDecimal("0.001"));
    private static final Instant C1200 = Instant.parse("2026-12-08T12:00:00Z");
    private static final Instant C1155 = C1200.minus(Duration.ofMinutes(5));
    private static final Instant C1205 = C1200.plus(Duration.ofMinutes(5));
    private static final Instant CREATED = C1200.plus(Duration.ofMinutes(2));

    private MutableClock clock;
    private InMemoryPriceAlertRepository repository;
    private FakeNotificationPublisher publisher;
    private PriceAlertService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(C1200.plus(Duration.ofMinutes(1)));
        repository = new InMemoryPriceAlertRepository();
        publisher = new FakeNotificationPublisher();
        service = newService();
    }

    private PriceAlertService newService() {
        return new PriceAlertService(repository, publisher, List.of(BTC, PEPE), clock);
    }

    private static Candle m5(Market market, Instant open, String high, String low, String close) {
        return new Candle(market.symbol(), Timeframe.M5, open, new BigDecimal(close), new BigDecimal(high),
                new BigDecimal(low), new BigDecimal(close), BigDecimal.ONE);
    }

    /** Cena 99 na żywo w świecy 12:00, alert na {@code target} o 12:02. */
    private Created createAfterLivePrice(String target, String note) {
        service.onLiveUpdate(m5(BTC, C1200, "100", "98.5", "99"));
        clock.set(CREATED);
        return (Created) service.create("btc", new BigDecimal(target), note);
    }

    // --- tworzenie -------------------------------------------------------------------------------

    @Test
    void anUnknownMarketIsRefused_andListsWhatIsKnown() {
        CreateResult result = service.create("xrp", new BigDecimal("2"), "");

        assertThat(result).isInstanceOf(UnknownMarket.class);
        assertThat(((UnknownMarket) result).known()).containsExactly("BTC", "PEPE");
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void withoutAnyPriceTheDirectionCannotBeDecided() {
        assertThat(service.create("btc", new BigDecimal("95"), "")).isEqualTo(new NoPrice("BTC"));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void aPriceFifteenMinutesOldStillCounts_oneSecondOlderDoesNot() {
        service.onLiveUpdate(m5(BTC, C1200, "100", "99", "99"));

        clock.advance(PriceAlertService.MAX_PRICE_AGE);
        assertThat(service.create("btc", new BigDecimal("95"), "")).isInstanceOf(Created.class);

        clock.advance(Duration.ofSeconds(1));
        assertThat(service.create("btc", new BigDecimal("95"), "")).isEqualTo(new NoPrice("BTC"));
    }

    @Test
    void aLevelUnderThePriceWaitsForAFall_overThePriceForARise() {
        Created below = createAfterLivePrice("95", "dobijamy h1 fvg");
        Created above = (Created) service.create("BTC", new BigDecimal("105"), "");

        assertThat(below.alert().direction()).isEqualTo(PriceAlertDirection.BELOW);
        assertThat(below.alert().referencePrice()).isEqualByComparingTo("99");
        assertThat(below.alert().note()).isEqualTo("dobijamy h1 fvg");
        assertThat(below.alert().createdAt()).isEqualTo(CREATED);
        assertThat(above.alert().direction()).isEqualTo(PriceAlertDirection.ABOVE);
        assertThat(repository.findActive()).hasSize(2);
    }

    @Test
    void aLevelExactlyAtThePriceIsNotStored() {
        service.onLiveUpdate(m5(BTC, C1200, "100", "99", "99"));

        assertThat(service.create("btc", new BigDecimal("99.0"), "")).isInstanceOf(AlreadyThere.class);
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void tenTimesThePriceIsAccepted_anythingFurtherIsTakenForATypo() {
        service.onLiveUpdate(m5(BTC, C1200, "100", "100", "100"));

        assertThat(service.create("btc", new BigDecimal("1000"), "")).isInstanceOf(Created.class);
        assertThat(service.create("btc", new BigDecimal("1000.01"), "")).isInstanceOf(Implausible.class);
        assertThat(service.create("btc", new BigDecimal("10"), "")).isInstanceOf(Created.class);
        assertThat(service.create("btc", new BigDecimal("9.99"), "")).isInstanceOf(Implausible.class);
    }

    // --- odpalanie na żywo -----------------------------------------------------------------------

    @Test
    void aWickThroughTheLevelFiresOnce_withTheNoteAndThePriceThatTouched() {
        createAfterLivePrice("95", "dobijamy h1 fvg");

        service.onLiveUpdate(m5(BTC, C1200, "100", "94", "97"));
        service.onLiveUpdate(m5(BTC, C1200, "100", "93", "96"));

        assertThat(publisher.sent()).hasSize(1);
        assertThat(publisher.sent().get(0)).contains("BTC dotknął 95 ↓", "„dobijamy h1 fvg”", "cena: 94");
        assertThat(repository.triggered()).containsExactly(
                new InMemoryPriceAlertRepository.Triggered(1, CREATED, new BigDecimal("94")));
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void touchingTheLevelExactlyIsEnough() {
        createAfterLivePrice("95", "");

        service.onLiveUpdate(m5(BTC, C1205, "99", "95", "98"));

        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void stoppingOneTickShortDoesNotFire() {
        createAfterLivePrice("95", "");

        service.onLiveUpdate(m5(BTC, C1205, "99", "95.01", "98"));

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void aRiseIsCaughtOnTheHigh() {
        createAfterLivePrice("105", "");

        service.onLiveUpdate(m5(BTC, C1205, "105.5", "98", "101"));

        assertThat(publisher.sent()).hasSize(1);
        assertThat(publisher.sent().get(0)).contains("BTC dotknął 105 ↑", "cena: 105.5");
    }

    @Test
    void aWickFromBeforeCreationInTheSameCandleDoesNotFire_aNewLowAfterItDoes() {
        // Knot do 94 był przed utworzeniem — świeca nadal go niesie w low.
        service.onLiveUpdate(m5(BTC, C1200, "100", "94", "99"));
        clock.set(CREATED);
        service.create("btc", new BigDecimal("95"), "");

        service.onLiveUpdate(m5(BTC, C1200, "100", "94", "98"));
        assertThat(publisher.sent()).isEmpty();

        service.onLiveUpdate(m5(BTC, C1200, "100", "93.5", "98"));
        assertThat(publisher.sent()).hasSize(1);
        assertThat(publisher.sent().get(0)).contains("cena: 93.5");
    }

    @Test
    void theSameForARise_aHighFromBeforeCreationDoesNotFire_aNewHighDoes() {
        service.onLiveUpdate(m5(BTC, C1200, "106", "99", "99"));
        clock.set(CREATED);
        service.create("btc", new BigDecimal("105"), "");

        service.onLiveUpdate(m5(BTC, C1200, "106", "99", "100"));
        assertThat(publisher.sent()).isEmpty();

        service.onLiveUpdate(m5(BTC, C1200, "106.5", "99", "100"));
        assertThat(publisher.sent()).singleElement().asString().contains("cena: 106.5");
    }

    @Test
    void theCloseOfTheCandleInProgressCountsEvenWithoutANewLow() {
        service.onLiveUpdate(m5(BTC, C1200, "100", "94", "99"));
        clock.set(CREATED);
        service.create("btc", new BigDecimal("95"), "");

        service.onLiveUpdate(m5(BTC, C1200, "100", "94", "94.5"));

        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void withoutTheStateAtCreation_theCandleInProgressCountsOnlyByItsClose() {
        // Cena z zamkniętej 11:55, w świecy 12:00 nic nie przyszło przed utworzeniem.
        service.closedCandles().onClosed(m5(BTC, C1155, "100", "99", "99"));
        clock.set(CREATED);
        service.create("btc", new BigDecimal("95"), "");

        service.closedCandles().onClosed(m5(BTC, C1200, "100", "94", "98"));
        assertThat(publisher.sent()).isEmpty();

        service.closedCandles().onClosed(m5(BTC, C1205, "98", "94", "97"));
        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void twoAlertsOnOneMarketAreIndependent() {
        createAfterLivePrice("95", "pierwszy");
        service.create("btc", new BigDecimal("90"), "drugi");

        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "96"));

        assertThat(publisher.sent()).singleElement().asString().contains("pierwszy");
        assertThat(repository.findActive()).singleElement().extracting(a -> a.note()).isEqualTo("drugi");
    }

    @Test
    void anotherMarketDoesNotFireIt() {
        createAfterLivePrice("95", "");

        service.onLiveUpdate(m5(PEPE, C1205, "99", "1", "50"));

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void sixDecimalPlacesAndMoreAreComparedExactly() {
        service.onLiveUpdate(m5(PEPE, C1200, "0.0000043", "0.0000042", "0.0000042"));
        clock.set(CREATED);
        Created created = (Created) service.create("pepe", new BigDecimal("0.0000041"), "");
        assertThat(created.alert().direction()).isEqualTo(PriceAlertDirection.BELOW);

        service.onLiveUpdate(m5(PEPE, C1205, "0.0000042", "0.0000041000001", "0.0000042"));
        assertThat(publisher.sent()).isEmpty();

        service.onLiveUpdate(m5(PEPE, C1205, "0.0000042", "0.00000409", "0.0000042"));
        assertThat(publisher.sent()).singleElement().asString().contains("PEPE dotknął 0.0000041", "cena: 0.00000409");
    }

    // --- zamknięte świece, restart ---------------------------------------------------------------

    @Test
    void aCandleThatClosedBeforeCreationIsIgnored() {
        createAfterLivePrice("95", "");

        service.closedCandles().warmUp(BTC.symbol(), Timeframe.M5, List.of(m5(BTC, C1155, "100", "80", "94")));

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void otherTimeframesAreIgnored_theM5AlreadyCarriesEveryPrice() {
        createAfterLivePrice("95", "");

        service.closedCandles().onClosed(new Candle(BTC.symbol(), Timeframe.H1, C1205, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE));

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void afterARestartTheWarmUpCatchesWhatHappenedWhileTheAppWasDown_andSaysItIsLate() {
        createAfterLivePrice("95", "z przestoju");
        clock.set(Instant.parse("2026-12-08T13:00:00Z"));
        PriceAlertService restarted = newService();

        restarted.closedCandles().warmUp(BTC.symbol(), Timeframe.M5, List.of(
                m5(BTC, C1155, "100", "80", "99"),
                // trwała przy utworzeniu, a stan z tamtej chwili przepadł z restartem — liczy się zamknięcie
                m5(BTC, C1200, "100", "90", "99"),
                m5(BTC, C1205, "99", "94", "97"),
                m5(BTC, C1205.plus(Duration.ofMinutes(5)), "99", "93", "97")));

        assertThat(publisher.sent()).singleElement().asString()
                .contains("„z przestoju”", "cena: 94", "wykryte z opóźnieniem — świeca 2026-12-08 12:05 UTC");
    }

    @Test
    void aClosedCandleSeenOnTimeIsNotCalledLate() {
        createAfterLivePrice("95", "");
        clock.set(C1205.plus(Duration.ofMinutes(5)).plus(Duration.ofSeconds(5)));

        service.closedCandles().onClosed(m5(BTC, C1205, "99", "94", "97"));

        assertThat(publisher.sent()).singleElement().asString().doesNotContain("opóźnieniem");
    }

    @Test
    void alertsStoredBeforeARestartAreWatchedLive() {
        createAfterLivePrice("95", "");
        PriceAlertService restarted = newService();

        restarted.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));

        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void whenTheDatabaseCannotMarkItTheMessageStillGoesOut_andOnlyOnce() {
        createAfterLivePrice("95", "");
        repository.failMarking();

        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));
        service.onLiveUpdate(m5(BTC, C1205, "99", "93", "97"));

        assertThat(publisher.sent()).hasSize(1);
    }

    // --- lista i anulowanie ----------------------------------------------------------------------

    @Test
    void theListIsInNumberOrder_withTheCurrentPriceWhenItIsFresh() {
        createAfterLivePrice("95", "pierwszy");
        service.onLiveUpdate(m5(PEPE, C1200, "0.0000042", "0.0000042", "0.0000042"));
        service.create("pepe", new BigDecimal("0.0000041"), "");
        service.create("btc", new BigDecimal("105"), "");

        assertThat(service.active()).extracting(a -> a.alert().id(), ActiveAlert::marketName)
                .containsExactly(tuple(1L, "BTC"),
                        tuple(2L, "PEPE"),
                        tuple(3L, "BTC"));
        assertThat(service.active().get(0).currentPrice()).hasValueSatisfying(p -> assertThat(p).isEqualByComparingTo("99"));

        clock.advance(PriceAlertService.MAX_PRICE_AGE.plusSeconds(1));
        assertThat(service.active().get(0).currentPrice()).isEmpty();
    }

    @Test
    void aTriggeredAlertLeavesTheList() {
        createAfterLivePrice("95", "");
        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));

        assertThat(service.active()).isEmpty();
    }

    @Test
    void aCancelledAlertIsNoLongerWatched() {
        createAfterLivePrice("95", "dobijamy");

        PriceAlertService.CancelResult result = service.cancel(1);
        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));

        assertThat(result).isInstanceOf(Cancelled.class);
        assertThat(((Cancelled) result).marketName()).isEqualTo("BTC");
        assertThat(publisher.sent()).isEmpty();
        assertThat(service.active()).isEmpty();
        assertThat(repository.findById(1)).hasValueSatisfying(
                stored -> assertThat(stored.status()).isEqualTo(PriceAlertStatus.CANCELLED));
    }

    @Test
    void cancellingTheSameAlertTwice() {
        createAfterLivePrice("95", "");
        service.cancel(1);

        assertThat(service.cancel(1)).isEqualTo(new AlreadyCancelled(1));
    }

    @Test
    void cancellingAnAlertThatAlreadyFiredSaysWhen() {
        createAfterLivePrice("95", "");
        clock.set(C1205.plusSeconds(30));
        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));

        assertThat(service.cancel(1)).isEqualTo(new AlreadyTriggered(1, C1205.plusSeconds(30)));
    }

    @Test
    void cancellingANumberThatNeverExisted() {
        assertThat(service.cancel(99)).isEqualTo(new NotFound(99));
    }

    @Test
    void alertsStoredBeforeARestartCanBeCancelled() {
        createAfterLivePrice("95", "");
        PriceAlertService restarted = newService();

        assertThat(restarted.cancel(1)).isInstanceOf(Cancelled.class);
        restarted.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));
        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void anAlertThatFiredButCouldNotBeMarkedIsClosedByCancelling() {
        // Odpalił, wiadomość poszła, zapis odpalenia się nie udał — w bazie wisi jako aktywny.
        createAfterLivePrice("95", "");
        repository.failMarking();
        service.onLiveUpdate(m5(BTC, C1205, "99", "94", "97"));

        assertThat(service.cancel(1)).isInstanceOf(Cancelled.class);
        assertThat(repository.findActive()).isEmpty();
        assertThat(newService().active()).isEmpty();
    }
}
