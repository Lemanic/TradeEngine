package pl.tradeengine.config;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import pl.tradeengine.adapter.inbound.CandleCollectionRunner;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleSource;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidCandleStream;
import pl.tradeengine.application.service.candle.CandleCollectionService;
import pl.tradeengine.domain.model.candle.Market;
import pl.tradeengine.application.service.SignalSources;
import pl.tradeengine.application.service.candle.CompositeClosedCandleListener;
import pl.tradeengine.application.service.candle.CandleSignalService;
import pl.tradeengine.application.service.candle.ShadowDivergenceService;
import pl.tradeengine.application.service.pricealert.PriceAlertService;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.port.DivergenceRepository;
import pl.tradeengine.domain.port.candle.CandleRepository;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;
import pl.tradeengine.domain.scenario.Scenario;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Cale zbieranie wisi na jednej fladze, ktora w profilu test jest wylaczona — bez tego testu zadne
 * uruchomienie nie dotykaloby MarketDataConfig i blad w zlozeniu beanow wyszedlby dopiero na
 * produkcji (jak przy FillAlertConfigTest).
 *
 * <p>Rynkow celowo nie ma: wtedy runner nie laczy sie ze strumieniem, wiec kontekst wstaje bez
 * ani jednego polaczenia z gielda.
 */
class MarketDataConfigTest {

    @Nested
    @SpringBootTest(properties = "market-data.hyperliquid.enabled=true")
    @ActiveProfiles("test")
    class WhenEnabled {

        @Autowired
        private ApplicationContext context;

        @Test
        void wiresTheWholeChain() {
            assertThat(context.getBean(CandleRepository.class)).isNotNull();
            assertThat(context.getBean(HyperliquidCandleSource.class)).isNotNull();
            assertThat(context.getBean(HyperliquidCandleStream.class)).isNotNull();
            assertThat(context.getBean(CandleCollectionService.class)).isNotNull();
            assertThat(context.getBean(CandleCollectionRunner.class).isRunning()).isTrue();
        }

        @Test
        void exposesNoScheduledExecutorThatSpringCouldTakeForEveryScheduledTask() {
            // Gdyby byl, @EnableScheduling wzialby go dla snapshotow portfela i alertow o filach.
            assertThat(context.getBeansOfType(ScheduledExecutorService.class)).isEmpty();
        }
    }

    @Nested
    @SpringBootTest(properties = {"market-data.hyperliquid.enabled=true", "market-data.hyperliquid.shadow.alerts=true"})
    @ActiveProfiles("test")
    class WhenHyperliquidAlertsAreOn {

        @Autowired
        private ApplicationContext context;

        @Test
        void computesDivergencesFromTheCandles_andWatchesPriceAlerts() {
            assertThat(kinds(context)).containsExactly(ShadowDivergenceService.class, PriceAlertService.class);
        }

        @Test
        void theSecondStrategyInstanceLivesOutsideSpring_soNothingIsDuplicated() {
            // Drugi DivergenceRepository rozjechalby wstrzykiwanie w WebhookProcessingService, a drugi
            // Scenario o tej samej nazwie wywrocilby ScenarioRegistry (toMap po name()).
            assertThat(context.getBeansOfType(DivergenceRepository.class)).hasSize(1);
            assertThat(context.getBeansOfType(Scenario.class).values())
                    .filteredOn(s -> s.name().equals("DOUBLE_DIVERGENCE_STRATEGY")).hasSize(1);
            assertThat(context.getBeansOfType(ShadowDivergenceRepository.class)).hasSize(1);
        }
    }

    @Nested
    @SpringBootTest(properties = {"market-data.hyperliquid.enabled=true", "market-data.hyperliquid.shadow.divergences=false"})
    @ActiveProfiles("test")
    class WhenDivergencesAreOff {

        @Autowired
        private ApplicationContext context;

        @Test
        void computesNoSignals_onlyWatchesPriceAlerts() {
            ClosedCandleListener listener = context.getBean(ClosedCandleListener.class);

            assertThat(listener).isSameAs(context.getBean(PriceAlertService.class).closedCandles());
        }
    }

    @Nested
    @SpringBootTest(properties = {"market-data.hyperliquid.enabled=true",
            "market-data.signals.momentum-price-fvg=HL"})
    @ActiveProfiles("test")
    class WhenMomentumPriceAndFvgComeFromHyperliquid {

        @Autowired
        private ApplicationContext context;

        @Test
        void bothDivergencesAndTheOtherSignalsAreComputedFromTheCandles() {
            assertThat(kinds(context))
                    .containsExactly(ShadowDivergenceService.class, CandleSignalService.class, PriceAlertService.class);
            assertThat(context.getBean(SignalSources.class).momentumPriceFvg()).isEqualTo(SignalSource.HL);
            assertThat(context.getBean(SignalSources.class).divergences()).isEqualTo(SignalSource.TV);
        }
    }

    @Nested
    @SpringBootTest(properties = {"market-data.hyperliquid.enabled=true", "market-data.signals.divergences=HL",
            "market-data.hyperliquid.shadow.alerts=true"})
    @ActiveProfiles("test")
    class WhenDivergencesComeFromHyperliquid {

        @Autowired
        private ApplicationContext context;

        @Test
        void divergencesAreComputed_andTheContextStillHasOneStrategyOfThatName() {
            assertThat(kinds(context)).containsExactly(ShadowDivergenceService.class, PriceAlertService.class);
            assertThat(context.getBeansOfType(Scenario.class).values())
                    .filteredOn(s -> s.name().equals("DOUBLE_DIVERGENCE_STRATEGY")).hasSize(1);
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("test")
    class WhenDisabled {

        @Autowired
        private ApplicationContext context;

        @Test
        void startsNothing_butTheCandleTableIsStillMapped() {
            // Encja jest skanowana zawsze — dlatego na prodzie tabela musi istniec niezaleznie od flagi.
            assertThat(context.getBeansOfType(CandleCollectionRunner.class)).isEmpty();
            assertThat(context.getBeansOfType(HyperliquidCandleStream.class)).isEmpty();
            assertThat(context.getBean(CandleRepository.class)).isNotNull();
            assertThat(context.getBean(ShadowDivergenceRepository.class)).isNotNull();
            assertThat(context.getBeansOfType(ClosedCandleListener.class)).isEmpty();
        }

        @Test
        void priceAlertsExistAnyway_theyJustNeverGetAPrice() {
            assertThat(context.getBean(PriceAlertService.class)).isNotNull();
        }
    }

    /**
     * Klasy odbiorców zamkniętych świec, w kolejności wywołania; odbiorca alertów cenowych —
     * rozpoznany po instancji z beana serwisu — jako {@code PriceAlertService}.
     */
    private static List<Class<?>> kinds(ApplicationContext context) {
        ClosedCandleListener listener = context.getBean(ClosedCandleListener.class);
        ClosedCandleListener priceAlerts = context.getBean(PriceAlertService.class).closedCandles();
        assertThat(listener).isInstanceOf(CompositeClosedCandleListener.class);
        return ((CompositeClosedCandleListener) listener).listeners().stream()
                .<Class<?>>map(l -> l == priceAlerts ? PriceAlertService.class : l.getClass())
                .toList();
    }

    @Test
    void rejectsAMarketWithoutCoinOrSymbol() {
        MarketDataProperties.MarketEntry noSymbol = entry("BTC", null);

        assertThatThrownBy(() -> MarketDataConfig.markets(List.of(noSymbol))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsTheSameCoinTwice_andTheSameSymbolForTwoCoins() {
        assertThatThrownBy(() -> MarketDataConfig.markets(List.of(entry("BTC", "BTCUSDT"), entry("BTC", "BTC2"))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("BTC");
        assertThatThrownBy(() -> MarketDataConfig.markets(List.of(entry("BTC", "BTCUSDT"), entry("UBTC", "BTCUSDT"))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("BTCUSDT");
    }

    @Test
    void keepsTheConfiguredOrderAndMultiplier() {
        MarketDataProperties.MarketEntry pepe = entry("kPEPE", "PEPEUSDT");
        pepe.setPriceMultiplier(new BigDecimal("0.001"));

        List<Market> markets = MarketDataConfig.markets(List.of(entry("TAO", "TAOUSDT"), pepe));

        assertThat(markets).extracting(Market::coin).containsExactly("TAO", "kPEPE");
        assertThat(markets.get(1).priceMultiplier()).isEqualByComparingTo("0.001");
    }

    private static MarketDataProperties.MarketEntry entry(String coin, String symbol) {
        MarketDataProperties.MarketEntry entry = new MarketDataProperties.MarketEntry();
        entry.setCoin(coin);
        entry.setSymbol(symbol);
        return entry;
    }
}
