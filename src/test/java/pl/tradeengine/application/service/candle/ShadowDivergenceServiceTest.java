package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.tradeengine.FakeAlertPublisher;
import pl.tradeengine.application.service.AlertDispatchService;
import pl.tradeengine.application.service.InMemoryAlertMuteRepository;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.scenario.DoubleDivergenceScenario;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Usluga na prawdziwej serii XYZ100 H1 z Hyperliquid — tej samej, na ktorej TradingView liczyl 30
 * alertow dywergencji (src/test/resources/hyperliquid/tv-divergences-hl-charts.csv).
 */
class ShadowDivergenceServiceTest {

    private static final Symbol XYZ = new Symbol("XYZ100USDC.P");
    private static final Duration H1 = Duration.ofHours(1);

    private record Series(List<Candle> warmUp, List<Candle> live, Set<String> tvAlerts) {
    }

    /** Seria XYZ100 H1: 401 swiec rozgrzewki przed pierwszym alertem, reszta "na zywo". */
    private static Series xyzH1(BigDecimal priceScale) throws IOException {
        List<Candle> candles = new ArrayList<>();
        Set<String> alerts = new TreeSet<>();
        long firstAlert = -1;
        boolean inSeries = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                ShadowDivergenceServiceTest.class.getResourceAsStream("/hyperliquid/tv-divergences-hl-charts.csv"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] f = line.split(",");
                if (f[0].equals("SERIES")) {
                    inSeries = f[1].equals("XYZ100USDC.P") && f[3].equals("H1");
                    if (inSeries) {
                        firstAlert = Long.parseLong(f[4]);
                    }
                } else if (inSeries && f[0].equals("CANDLE")) {
                    candles.add(new Candle(XYZ, Timeframe.H1, Instant.ofEpochSecond(Long.parseLong(f[1])),
                            new BigDecimal(f[2]).multiply(priceScale), new BigDecimal(f[3]).multiply(priceScale),
                            new BigDecimal(f[4]).multiply(priceScale), new BigDecimal(f[5]).multiply(priceScale),
                            BigDecimal.ONE));
                } else if (inSeries && f[0].equals("ALERT")) {
                    alerts.add(Instant.ofEpochSecond(Long.parseLong(f[1])) + " " + f[2]);
                }
            }
        }
        Instant split = Instant.ofEpochSecond(firstAlert).minus(H1.multipliedBy(2));
        List<Candle> warm = candles.stream().filter(c -> c.openTime().isBefore(split)).toList();
        List<Candle> live = candles.stream().filter(c -> !c.openTime().isBefore(split)).toList();
        return new Series(warm, live, alerts);
    }

    private MutableClock clock;
    private InMemoryShadowDivergenceRepository repository;
    private ShadowDivergenceService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-11-28T15:00:00Z"));
        repository = new InMemoryShadowDivergenceRepository();
        service = new ShadowDivergenceService(repository, null, clock);
    }

    private static Set<String> asAlerts(List<ShadowDivergence> divergences) {
        Set<String> out = new TreeSet<>();
        divergences.forEach(d -> out.add(d.candleCloseTime() + " " + d.direction()));
        return out;
    }

    @Test
    void liveCandlesAfterAWarmUpGiveExactlyTheTradingViewAlerts() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);

        service.warmUp(XYZ, Timeframe.H1, series.warmUp());
        series.live().forEach(service::onClosed);

        assertThat(asAlerts(repository.all())).isEqualTo(series.tvAlerts()).hasSize(30);
    }

    @Test
    void theWarmUpNeitherStoresNorReportsAnything() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        List<Candle> everything = new ArrayList<>(series.warmUp());
        everything.addAll(series.live());

        service.warmUp(XYZ, Timeframe.H1, everything);

        assertThat(repository.all()).isEmpty();
    }

    @Test
    void storesThePivotCandleAndWhenItWasDetected() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        service.warmUp(XYZ, Timeframe.H1, series.warmUp());

        series.live().forEach(service::onClosed);

        ShadowDivergence first = repository.all().get(0);
        // swieca potwierdzenia zamyka sie w candleCloseTime, piwot to swieca przed nia
        assertThat(first.pivotOpenTime()).isEqualTo(first.candleCloseTime().minus(H1.multipliedBy(2)));
        assertThat(first.detectedAt()).isEqualTo(clock.instant());
        assertThat(first.timeframe()).isEqualTo(Timeframe.H1);
        assertThat(first.symbol()).isEqualTo(XYZ);
        assertThat(first.id()).isNotNull();
    }

    @Test
    void pricesOfAFractionOfACentGiveTheSameDivergences() throws IOException {
        // kPEPE po przeliczeniu na sztuke kosztuje ~0.000004. PriceCandleUtils.hlc3 obcina do 8 miejsc
        // po przecinku — na takich cenach WaveTrend liczylby smieci. Ta sama seria przeskalowana do
        // tego rzedu wielkosci musi dac te same dywergencje (WaveTrend nie zalezy od skali).
        Series scaled = xyzH1(new BigDecimal("0.000000001"));

        service.warmUp(XYZ, Timeframe.H1, scaled.warmUp());
        scaled.live().forEach(service::onClosed);

        assertThat(asAlerts(repository.all())).isEqualTo(scaled.tvAlerts());
    }

    @Test
    void aCandleSeenTwiceOrOlderIsIgnored() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        service.warmUp(XYZ, Timeframe.H1, series.warmUp());

        for (Candle candle : series.live()) {
            service.onClosed(candle);
            service.onClosed(candle);
            service.onClosed(series.warmUp().get(0));
        }

        assertThat(asAlerts(repository.all())).isEqualTo(series.tvAlerts());
    }

    @Test
    void ignoresTimeframesOutsideTheStrategy() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        List<Candle> asM5 = series.live().stream()
                .map(c -> new Candle(c.symbol(), Timeframe.M5, c.openTime(), c.open(), c.high(), c.low(), c.close(), c.volume()))
                .toList();

        asM5.forEach(service::onClosed);

        assertThat(repository.all()).isEmpty();
        assertThat(ShadowDivergenceService.TIMEFRAMES).doesNotContain(Timeframe.M5, Timeframe.M1, Timeframe.M3)
                .contains(Timeframe.M15, Timeframe.H1, Timeframe.H8, Timeframe.D2, Timeframe.D3, Timeframe.W1);
    }

    @Test
    void aSeriesWithoutWarmUpStillWorks_itJustStartsCold() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        List<Candle> all = new ArrayList<>(series.warmUp());
        all.addAll(series.live());

        all.forEach(service::onClosed);

        // bez rozgrzewki liczy od zera — po kilkuset swiecach dochodzi do tego samego co TV
        assertThat(asAlerts(repository.all())).containsAll(series.tvAlerts());
    }

    @Test
    void passesEverySavedDivergenceToTheAlerts_whichLabelThem() throws IOException {
        Series series = xyzH1(BigDecimal.ONE);
        FakeAlertPublisher publisher = new FakeAlertPublisher();
        ShadowDivergenceAlerts alerts = new ShadowDivergenceAlerts(
                new DoubleDivergenceScenario(new ShadowDivergenceSignals(repository)),
                new AlertDispatchService(publisher, new InMemoryAlertMuteRepository()),
                tf -> true, Set.of(Timeframe.H1), Duration.ofDays(3650), clock);
        ShadowDivergenceService withAlerts = new ShadowDivergenceService(repository, alerts, clock);
        withAlerts.warmUp(XYZ, Timeframe.H1, series.warmUp());

        series.live().forEach(withAlerts::onClosed);

        // H1 wymaga pary: alertow mniej niz dywergencji, ale kazdy z przedrostkiem i na swiecy dywergencji
        assertThat(publisher.allAlerts()).isNotEmpty().hasSizeLessThan(repository.all().size());
        assertThat(publisher.allAlerts()).allSatisfy(a -> {
            assertThat(a.getDescription()).startsWith("HL · DoubleDiv |");
            assertThat(a.getScenarioName()).isEqualTo("DOUBLE_DIVERGENCE_STRATEGY");
        });
        Set<Instant> divergenceCloses = new TreeSet<>();
        repository.all().forEach(d -> divergenceCloses.add(d.candleCloseTime()));
        assertThat(publisher.allAlerts()).allSatisfy(a -> assertThat(divergenceCloses).contains(a.getTimestamp().toInstant()));
    }
}
