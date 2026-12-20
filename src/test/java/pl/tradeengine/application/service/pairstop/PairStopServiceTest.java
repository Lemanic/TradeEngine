package pl.tradeengine.application.service.pairstop;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.candle.MutableClock;
import pl.tradeengine.application.service.pairstop.PairStopService.Cancelled;
import pl.tradeengine.application.service.pairstop.PairStopService.Created;
import pl.tradeengine.application.service.pairstop.PairStopService.Moved;
import pl.tradeengine.application.service.pairstop.PairStopService.NoPrice;
import pl.tradeengine.application.service.pairstop.PairStopService.NoStop;
import pl.tradeengine.application.service.pairstop.PairStopService.NotAPair;
import pl.tradeengine.application.service.pairstop.PairStopService.PositionsGone;
import pl.tradeengine.application.service.pairstop.PairStopService.SameDirection;
import pl.tradeengine.application.service.pairstop.PairStopService.SetResult;
import pl.tradeengine.application.service.pairstop.PairStopService.Status;
import pl.tradeengine.application.service.pairstop.PairStopService.UnknownCoin;
import pl.tradeengine.application.service.pairstop.PairStopService.WouldTriggerNow;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.domain.model.pairstop.ClosedLeg;
import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stop na parze: long ETH 0,5 po 2000 i short BTC 0,01 po 100 000 — po 1000 $ na nogę, więc wynik
 * to {@code 0,5·(ETH − 2000) − 0,01·(BTC − 100 000)} i ETH po 1980 daje dokładnie −10 $.
 */
class PairStopServiceTest {

    private static final Market ETH = new Market("ETH", new Symbol("ETHUSD"), BigDecimal.ONE);
    private static final Market BTC = new Market("BTC", new Symbol("BTCUSD"), BigDecimal.ONE);
    private static final Market TAO = new Market("TAO", new Symbol("TAOBUSD"), BigDecimal.ONE);
    private static final Market PEPE = new Market("kPEPE", new Symbol("PEPEUSD"), new BigDecimal("0.001"));

    private static final PairLeg LONG_ETH = new PairLeg("ETH", new BigDecimal("0.5"), new BigDecimal("2000"));
    private static final PairLeg SHORT_BTC = new PairLeg("BTC", new BigDecimal("-0.01"), new BigDecimal("100000"));

    private static final Duration MAX_PRICE_AGE = Duration.ofSeconds(60);
    private static final Duration BLIND_AFTER = Duration.ofMinutes(5);
    private static final Instant START = Instant.parse("2026-12-19T12:00:30Z");

    private MutableClock clock;
    private InMemoryPairStopRepository repository;
    private FakePairPositionSource positions;
    private FakeNotificationPublisher publisher;
    private PairStopService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(START);
        repository = new InMemoryPairStopRepository();
        positions = new FakePairPositionSource();
        publisher = new FakeNotificationPublisher();
        service = newService();
        positions.set(LONG_ETH, SHORT_BTC);
    }

    private PairStopService newService() {
        return new PairStopService(repository, positions, publisher, List.of(ETH, BTC, TAO, PEPE), clock,
                MAX_PRICE_AGE, BLIND_AFTER, Duration.ofSeconds(30));
    }

    private void price(Market market, String close) {
        Instant open = Instant.parse("2026-12-19T12:00:00Z");
        service.onLiveUpdate(new Candle(market.symbol(), Timeframe.M5, open, new BigDecimal(close),
                new BigDecimal(close), new BigDecimal(close), new BigDecimal(close), BigDecimal.ONE));
    }

    private Created stopAt(String level) {
        price(ETH, "2000");
        price(BTC, "100000");
        return (Created) service.set(new BigDecimal(level));
    }

    // --- zakładanie --------------------------------------------------------------------------------

    @Test
    void createsAStopOnTheTwoOppositePositions_withTheResultAtThatMoment() {
        price(ETH, "2010");
        price(BTC, "100000");

        SetResult result = service.set(new BigDecimal("-10"));

        assertThat(result).isInstanceOfSatisfying(Created.class, created -> {
            assertThat(created.stop().longCoin()).isEqualTo("ETH");
            assertThat(created.stop().shortCoin()).isEqualTo("BTC");
            assertThat(created.stop().level()).isEqualByComparingTo("-10");
            assertThat(created.pnl()).isEqualByComparingTo("5");
        });
        assertThat(repository.changes()).singleElement().satisfies(change -> {
            assertThat(change.from()).isNull();
            assertThat(change.to()).isEqualByComparingTo("-10");
            assertThat(change.pnl()).isEqualByComparingTo("5");
        });
    }

    @Test
    void theDirectionComesFromTheExchange_soAReversedPairWorksToo() {
        positions.set(new PairLeg("BTC", new BigDecimal("0.01"), new BigDecimal("100000")),
                new PairLeg("ETH", new BigDecimal("-0.5"), new BigDecimal("2000")));
        price(ETH, "2000");
        price(BTC, "100000");

        Created created = (Created) service.set(new BigDecimal("-10"));

        assertThat(created.stop().longCoin()).isEqualTo("BTC");
        assertThat(created.stop().shortCoin()).isEqualTo("ETH");
    }

    @Test
    void refusesWithoutExactlyTwoPositions() {
        price(ETH, "2000");
        price(BTC, "100000");
        price(TAO, "300");

        positions.set();
        assertThat(service.set(new BigDecimal("-10"))).isInstanceOf(NotAPair.class);
        positions.set(LONG_ETH);
        assertThat(service.set(new BigDecimal("-10"))).isInstanceOf(NotAPair.class);
        positions.set(LONG_ETH, SHORT_BTC, new PairLeg("TAO", new BigDecimal("3"), new BigDecimal("300")));
        assertThat(service.set(new BigDecimal("-10"))).isInstanceOfSatisfying(NotAPair.class,
                notAPair -> assertThat(notAPair.open()).hasSize(3));

        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void aZeroSizedPositionDoesNotCountAsOne() {
        price(ETH, "2000");
        price(BTC, "100000");
        positions.set(LONG_ETH, SHORT_BTC, new PairLeg("TAO", BigDecimal.ZERO, new BigDecimal("300")));

        assertThat(service.set(new BigDecimal("-10"))).isInstanceOf(Created.class);
    }

    @Test
    void refusesTwoPositionsInTheSameDirection() {
        price(ETH, "2000");
        price(BTC, "100000");
        positions.set(LONG_ETH, new PairLeg("BTC", new BigDecimal("0.01"), new BigDecimal("100000")));

        assertThat(service.set(new BigDecimal("-10"))).isInstanceOf(SameDirection.class);
    }

    @Test
    void refusesACoinOutsideTheCollectedMarkets() {
        price(ETH, "2000");
        positions.set(LONG_ETH, new PairLeg("SOL", new BigDecimal("-5"), new BigDecimal("200")));

        assertThat(service.set(new BigDecimal("-10"))).isEqualTo(new UnknownCoin("SOL"));
    }

    @Test
    void refusesWithoutAFreshPriceOfEitherLeg() {
        price(ETH, "2000");
        assertThat(service.set(new BigDecimal("-10"))).isEqualTo(new NoPrice("BTC"));

        price(BTC, "100000");
        clock.advance(MAX_PRICE_AGE.plusSeconds(1));
        assertThat(service.set(new BigDecimal("-10"))).isInstanceOf(NoPrice.class);
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void refusesALevelAtOrAboveTheResult_becauseItWouldFireAtOnce() {
        price(ETH, "2010");
        price(BTC, "100000");

        assertThat(service.set(new BigDecimal("5"))).isInstanceOf(WouldTriggerNow.class);
        assertThat(service.set(new BigDecimal("4.99"))).isInstanceOf(Created.class);
    }

    @Test
    void aStopCanStartInProfit() {
        price(ETH, "2060");
        price(BTC, "100000");

        Created created = (Created) service.set(new BigDecimal("+5"));

        assertThat(created.pnl()).isEqualByComparingTo("30");
        assertThat(created.stop().level()).isEqualByComparingTo("5");
    }

    @Test
    void theStartFailsLoudly_whenThePositionsCannotBeRead() {
        positions.failing();

        assertThatThrownBy(() -> service.set(new BigDecimal("-10"))).isInstanceOf(IllegalStateException.class);
        assertThat(repository.findActive()).isEmpty();
    }

    // --- wyzwolenie --------------------------------------------------------------------------------

    @Test
    void firesOnceWhenTheResultReachesTheLevel_exactly() {
        stopAt("-10");

        price(ETH, "1980.02");
        assertThat(publisher.sent()).isEmpty();

        price(ETH, "1980");
        assertThat(publisher.sent()).singleElement().asString()
                .startsWith("🛑 SL PARY ETH/BTC: wynik −10 $ (stop −10 $)")
                .contains("ZAMKNIJ PARĘ: long ETH 0,5 · short BTC 0,01");

        price(ETH, "1970");
        assertThat(publisher.sent()).hasSize(1);
        InMemoryPairStopRepository.Row row = repository.row(1);
        assertThat(row.status()).isEqualTo(PairStopStatus.TRIGGERED);
        assertThat(row.closedPnl()).isEqualByComparingTo("-10");
        assertThat(repository.findActive()).isEmpty();
    }

    @Test
    void theShortLegMovingAgainstUsFiresToo() {
        stopAt("-10");

        price(BTC, "100999");
        assertThat(publisher.sent()).isEmpty();
        price(BTC, "101000");
        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void bothLegsMovingTogetherCancelOut() {
        stopAt("-10");

        // Cały rynek −5% krokami po 0,5%: ceny nóg przychodzą osobno, więc między nimi wynik na chwilę
        // spada o 5 $, ale ratio stoi i stop przy −10 $ nie reaguje.
        for (int step = 1; step <= 10; step++) {
            price(ETH, String.valueOf(2000 - 10 * step));
            price(BTC, String.valueOf(100000 - 500 * step));
        }

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void aStalePriceDoesNotDecide() {
        stopAt("-10");
        clock.advance(MAX_PRICE_AGE.plusSeconds(1));

        // Świeża tylko cena ETH; BTC sprzed ponad minuty — wyniku nie liczymy.
        price(ETH, "1900");

        assertThat(publisher.sent()).isEmpty();
        price(BTC, "100000");
        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void aFailedWriteDoesNotStopTheAlert() {
        stopAt("-10");
        repository.failing(true);

        price(ETH, "1970");
        price(ETH, "1960");

        assertThat(publisher.sent()).hasSize(1);
    }

    @Test
    void anActiveStopSurvivesARestart() {
        stopAt("-10");

        service = newService();
        service.start();
        try {
            price(ETH, "1980");
            price(BTC, "100000");
            // Odświeżenie na wątku startu mogło nie zdążyć — nogi dociągamy jawnie.
            service.refresh();
        } finally {
            service.stop();
        }

        assertThat(publisher.sent()).singleElement().asString().startsWith("🛑 SL PARY ETH/BTC");
    }

    @Test
    void usesTheExchangeUnits_forMarketsPricedPerThousand() {
        positions.set(new PairLeg("kPEPE", new BigDecimal("100000"), new BigDecimal("0.01")), SHORT_BTC);
        price(BTC, "100000");
        // Świeca jest za sztukę: 0,00001 $ to 0,01 $ za 1000, czyli cena wejścia kPEPE.
        price(PEPE, "0.00001");
        service.set(new BigDecimal("-10"));

        price(PEPE, "0.0000099");

        assertThat(publisher.sent()).singleElement().asString().contains("wynik −10 $");
    }

    // --- przesuwanie i usuwanie --------------------------------------------------------------------

    @Test
    void movesAnExistingStop_toBreakEvenOnceThePairRuns() {
        stopAt("-10");
        price(ETH, "2060");

        SetResult result = service.set(new BigDecimal("0.5"));

        assertThat(result).isInstanceOfSatisfying(Moved.class, moved -> {
            assertThat(moved.from()).isEqualByComparingTo("-10");
            assertThat(moved.stop().level()).isEqualByComparingTo("0.5");
            assertThat(moved.pnl()).isEqualByComparingTo("30");
            assertThat(moved.widened()).isFalse();
        });
        assertThat(repository.changes()).hasSize(2).last().satisfies(change -> {
            assertThat(change.from()).isEqualByComparingTo("-10");
            assertThat(change.to()).isEqualByComparingTo("0.5");
        });

        price(ETH, "2001.02");
        assertThat(publisher.sent()).isEmpty();
        price(ETH, "2001");
        assertThat(publisher.sent()).singleElement().asString().contains("(stop +0,50 $)");
    }

    @Test
    void wideningIsAllowedButMarked() {
        stopAt("-10");

        Moved moved = (Moved) service.set(new BigDecimal("-20"));

        assertThat(moved.widened()).isTrue();
    }

    @Test
    void aMoveAtOrAboveTheResultIsRefused() {
        stopAt("-10");
        price(ETH, "2010");

        assertThat(service.set(new BigDecimal("5"))).isInstanceOf(WouldTriggerNow.class);
        assertThat(repository.findActive().orElseThrow().level()).isEqualByComparingTo("-10");
    }

    @Test
    void aMoveKeepsTheOriginalPair_evenIfAThirdPositionAppeared() {
        stopAt("-10");
        positions.set(LONG_ETH, SHORT_BTC, new PairLeg("TAO", new BigDecimal("3"), new BigDecimal("300")));

        assertThat(service.set(new BigDecimal("-5"))).isInstanceOf(Moved.class);
    }

    @Test
    void aCancelledStopNeverFires() {
        stopAt("-10");

        assertThat(service.cancel()).isInstanceOf(Cancelled.class);
        price(ETH, "1900");

        assertThat(publisher.sent()).isEmpty();
        assertThat(repository.row(1).status()).isEqualTo(PairStopStatus.CANCELLED);
        assertThat(service.cancel()).isInstanceOf(NoStop.class);
    }

    @Test
    void aCommandAfterBothLegsWereClosedEndsTheStop() {
        stopAt("-10");
        positions.set();

        SetResult result = service.set(new BigDecimal("-5"));

        assertThat(result).isInstanceOf(PositionsGone.class);
        assertThat(repository.row(1).status()).isEqualTo(PairStopStatus.ENDED);
    }

    // --- odświeżanie -------------------------------------------------------------------------------

    @Test
    void endsTheStopWhenBothLegsAreClosedOutsideIt() {
        stopAt("-10");
        positions.set();

        service.refresh();

        assertThat(publisher.sent()).singleElement().asString()
                .isEqualTo("ℹ️ Pozycje ETH/BTC zamknięte poza stopem — SL pary (−10 $) zakończony.");
        assertThat(repository.row(1).status()).isEqualTo(PairStopStatus.ENDED);
    }

    @Test
    void keepsWatchingTheRemainingLeg_whenTheLegsAreReducedSeparately() {
        stopAt("-10");
        positions.set(LONG_ETH);
        service.refresh();

        price(BTC, "120000");
        assertThat(publisher.sent()).isEmpty();
        price(ETH, "1980");
        assertThat(publisher.sent()).singleElement().asString().contains("ZAMKNIJ PARĘ: long ETH 0,5");
    }

    @Test
    void warnsOnceAboutAThirdPosition_andKeepsCountingOnlyThePair() {
        stopAt("-10");
        PairLeg tao = new PairLeg("TAO", new BigDecimal("3"), new BigDecimal("300"));
        positions.set(LONG_ETH, SHORT_BTC, tao);
        price(TAO, "100");

        service.refresh();
        service.refresh();

        assertThat(publisher.sent()).singleElement().asString()
                .isEqualTo("⚠️ Na subkoncie jest też: long TAO 3. SL pary ETH/BTC liczy dalej tylko ETH i BTC.");
    }

    @Test
    void warnsOnceWhenPricesGoStale_andOnceWhenTheyAreBack() {
        stopAt("-10");
        clock.advance(MAX_PRICE_AGE.plusSeconds(1));

        service.refresh();
        service.refresh();
        price(ETH, "2000");
        price(BTC, "100000");
        service.refresh();

        assertThat(publisher.sent()).containsExactly(
                "⚠️ Brak świeżej ceny ETH od ponad 60 s — SL pary ETH/BTC nie jest sprawdzany.",
                "✅ Ceny wróciły — SL pary ETH/BTC znów sprawdzany.");
    }

    @Test
    void noPriceWarningRightAfterARestart_beforeTheStreamDeliveredAnything() {
        stopAt("-10");
        service = newService();

        service.refresh();
        clock.advance(MAX_PRICE_AGE);
        service.refresh();
        assertThat(publisher.sent()).isEmpty();

        clock.advance(Duration.ofSeconds(1));
        service.refresh();
        assertThat(publisher.sent()).singleElement().asString().startsWith("⚠️ Brak świeżej ceny ETH");
    }

    @Test
    void warnsWhenThePositionsCannotBeReadForLong_butNotAfterOneMiss() {
        stopAt("-10");
        positions.failing();

        clock.advance(Duration.ofMinutes(1));
        service.refresh();
        assertThat(publisher.sent()).isEmpty();

        clock.advance(BLIND_AFTER);
        service.refresh();
        service.refresh();
        positions.set(LONG_ETH, SHORT_BTC);
        price(ETH, "2000");
        price(BTC, "100000");
        service.refresh();

        assertThat(publisher.sent()).containsExactly(
                "⚠️ Od ponad 5 min nie mogę odczytać pozycji subkonta — SL pary ETH/BTC liczy na ostatnio znanych nogach.",
                "✅ Odczyt pozycji subkonta wrócił.");
    }

    @Test
    void aFailedReadDoesNotEndTheStop() {
        stopAt("-10");
        positions.failing();

        service.refresh();
        price(ETH, "1980");

        assertThat(repository.row(1).status()).isEqualTo(PairStopStatus.TRIGGERED);
    }

    // --- stan --------------------------------------------------------------------------------------

    @Test
    void statusShowsTheStopTheResultAndTheRatio() {
        stopAt("-10");
        price(ETH, "2060");

        Status status = service.status();

        assertThat(status.stop()).isPresent();
        assertThat(status.pnl()).hasValueSatisfying(pnl -> assertThat(pnl).isEqualByComparingTo("30"));
        assertThat(status.ratio()).hasValueSatisfying(ratio -> assertThat(ratio).isEqualByComparingTo("0.0206"));
    }

    @Test
    void statusWithoutAStopShowsThePositions() {
        price(ETH, "2000");
        price(BTC, "100000");

        Status status = service.status();

        assertThat(status.stop()).isEmpty();
        assertThat(status.open()).containsExactly(LONG_ETH, SHORT_BTC);
        assertThat(status.pnl()).hasValueSatisfying(pnl -> assertThat(pnl).isEqualByComparingTo("0"));
    }

    // --- zamykanie (etap 1) ------------------------------------------------------------------------

    private FakePairCloser closer;
    private final List<Runnable> queued = new java.util.ArrayList<>();

    /** Serwis z zamykaniem; zamykanie czeka w kolejce, póki test go nie puści — jak osobny wątek w aplikacji. */
    private void withCloser() {
        closer = new FakePairCloser();
        service = new PairStopService(repository, positions, publisher, List.of(ETH, BTC, TAO, PEPE), clock,
                MAX_PRICE_AGE, BLIND_AFTER, Duration.ofSeconds(30), closer, queued::add);
    }

    private void runQueued() {
        List<Runnable> now = List.copyOf(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    @Test
    void withACloser_theAlertGoesFirst_thenThePairIsClosed_thenTheReport() {
        withCloser();
        closer.answer(legs -> new PairCloseResult(List.of(
                new ClosedLeg("ETH", new BigDecimal("0.5"), new BigDecimal("1979"), new BigDecimal("-10.5")),
                new ClosedLeg("BTC", new BigDecimal("0.01"), new BigDecimal("100010"), new BigDecimal("-0.1"))),
                List.of(), List.of(), new BigDecimal("0.9")));
        stopAt("-10");

        price(ETH, "1980");

        assertThat(publisher.sent()).singleElement().asString()
                .startsWith("🛑 SL PARY ETH/BTC: wynik −10 $ (stop −10 $)")
                .contains("Zamykam parę: long ETH 0,5 · short BTC 0,01")
                .doesNotContain("Aplikacja niczego nie zamknęła");
        assertThat(closer.calls()).as("zamykanie nie na wątku świec").isEmpty();

        runQueued();

        assertThat(closer.calls()).containsExactly(List.of(LONG_ETH, SHORT_BTC));
        assertThat(publisher.sent()).hasSize(2);
        assertThat(publisher.sent().get(1))
                .startsWith("✅ Para ETH/BTC zamknięta: ETH 0,5 po 1979 · BTC 0,01 po 100010")
                .contains("wynik ≈ −10,60 $ · prowizje 0,90 $ · po prowizjach −11,50 $");
        assertThat(repository.row(1).status()).isEqualTo(PairStopStatus.TRIGGERED);
    }

    @Test
    void withACloser_creatingTheStopSaysItWillClose() {
        withCloser();
        Created created = stopAt("-10");

        assertThat(created.closes()).isTrue();
        assertThat(PairStopMessages.reply(created)).contains("aplikacja sama zamknie obie nogi")
                .doesNotContain("niczego nie zamyka");
    }

    @Test
    void withoutACloser_creatingTheStopSaysAlertOnly() {
        Created created = stopAt("-10");

        assertThat(created.closes()).isFalse();
        assertThat(PairStopMessages.reply(created)).contains("aplikacja niczego nie zamyka");
    }

    @Test
    void withACloser_itClosesOnce_evenIfPricesKeepFalling() {
        withCloser();
        stopAt("-10");

        price(ETH, "1980");
        price(ETH, "1970");
        price(BTC, "101000");
        runQueued();

        assertThat(closer.calls()).hasSize(1);
    }

    @Test
    void aLegLeftOpenIsReportedAsCloseByHand() {
        withCloser();
        PairLeg rest = new PairLeg("ETH", new BigDecimal("0.2"), new BigDecimal("2000"));
        closer.answer(legs -> new PairCloseResult(List.of(
                new ClosedLeg("BTC", new BigDecimal("0.01"), new BigDecimal("100010"), new BigDecimal("-0.1"))),
                List.of(rest), List.of("ETH: Order could not immediately match against any resting orders.")));
        stopAt("-10");

        price(ETH, "1980");
        runQueued();

        assertThat(publisher.sent().get(1))
                .startsWith("❌ Para ETH/BTC NIE zamknięta — ZAMKNIJ RĘCZNIE: long ETH 0,2")
                .contains("zamknięte: BTC 0,01 po 100010")
                .contains("błąd: ETH: Order could not immediately match")
                .contains("wynik ≈ −0,10 $ (bez prowizji — nie udało się ich odczytać)");
    }

    @Test
    void unknownStateAfterClosingSaysCheckTheExchange() {
        withCloser();
        closer.answer(legs -> new PairCloseResult(List.of(), null, List.of("odczyt pozycji po zamknieciu: timeout")));
        stopAt("-10");

        price(ETH, "1980");
        runQueued();

        assertThat(publisher.sent().get(1)).contains("SPRAWDŹ NA GIEŁDZIE").contains("zamknięte: nic");
    }

    @Test
    void aCloserThatThrowsStillEndsWithAMessage() {
        withCloser();
        closer.failWith(new IllegalStateException("Hyperliquid nieosiagalny"));
        stopAt("-10");

        price(ETH, "1980");
        runQueued();

        assertThat(publisher.sent()).hasSize(2);
        assertThat(publisher.sent().get(1))
                .startsWith("❌ Nie udało się zamknąć pary ETH/BTC — ZAMKNIJ RĘCZNIE: long ETH 0,5 · short BTC 0,01")
                .contains("Hyperliquid nieosiagalny");
    }

    @Test
    void anExecutorThatRefusesStillEndsWithAMessage() {
        closer = new FakePairCloser();
        service = new PairStopService(repository, positions, publisher, List.of(ETH, BTC, TAO, PEPE), clock,
                MAX_PRICE_AGE, BLIND_AFTER, Duration.ofSeconds(30), closer, task -> {
                    throw new java.util.concurrent.RejectedExecutionException("zamkniety");
                });
        stopAt("-10");

        price(ETH, "1980");

        assertThat(closer.calls()).isEmpty();
        assertThat(publisher.sent()).hasSize(2);
        assertThat(publisher.sent().get(1)).startsWith("❌ Nie udało się zamknąć pary ETH/BTC — ZAMKNIJ RĘCZNIE");
    }

    @Test
    void cancellingTheStopMeansNothingIsClosed() {
        withCloser();
        stopAt("-10");
        service.cancel();

        price(ETH, "1900");
        runQueued();

        assertThat(closer.calls()).isEmpty();
    }
}
