package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.tradeengine.FakeNotificationPublisher;
import pl.tradeengine.application.service.accumulation.AccumulationDryRunService;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The dry run is built inside {@code MarketDataConfig}, not as a bean (a second {@code ClosedCandleListener} bean would
 * break injection). Spring tests here run without markets, so the assembly is checked directly.
 */
class AccumulationDryRunWiringTest {

    private static final AccumulationTradeRepository NO_HISTORY = new AccumulationTradeRepository() {
        @Override
        public AccumulationTrade save(AccumulationTrade trade) {
            return trade;
        }

        @Override
        public List<AccumulationTrade> findBySymbol(String symbol) {
            return List.of();
        }
    };

    @TempDir
    Path dir;

    @Test
    void aSymbolThatIsNotCollectedStopsTheStartInsteadOfStayingSilent() {
        MarketDataConfig config = new MarketDataConfig(properties("ETH", "ETHUSD"));
        AccumulationDryRunProperties dryRun = dryRun("BTCUSD");

        assertThatThrownBy(() -> config.accumulationDryRun(dryRun, NO_HISTORY, new FakeNotificationPublisher()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("BTCUSD");
    }

    @Test
    void buildsTheDryRunForACollectedMarketWithTheDocumentedDefaults() {
        MarketDataConfig config = new MarketDataConfig(properties("BTC", "BTCUSD"));
        AccumulationDryRunProperties dryRun = dryRun("BTCUSD");

        AccumulationDryRunService service = config.accumulationDryRun(dryRun, NO_HISTORY, new FakeNotificationPublisher());

        assertThat(service).isNotNull();
        // the plan of docs/momentum-accumulation-research.md 3.11
        assertThat(dryRun.getStartCapital()).isEqualTo(500);
        assertThat(dryRun.getFloorPrice()).isEqualTo(20_000);
        assertThat(dryRun.getTargetPrice()).isEqualTo(30_000);
        assertThat(dryRun.getLossAtFloor()).isEqualTo(0.70);
        assertThat(dryRun.getBasePositionShare()).isEqualTo(0.30);
        assertThat(dryRun.getMaxLeverage()).isEqualTo(2.0);
        assertThat(dryRun.getTopUps()).singleElement().satisfies(t -> {
            assertThat(t.getPrice()).isEqualTo(35_000);
            assertThat(t.getUsd()).isEqualTo(500);
        });
        assertThat(dryRun.getSellMode()).isEqualTo(pl.tradeengine.domain.accumulation.AccumulationLedger.SellMode.REPAY_LOAN);
        assertThat(dryRun.getBuy().getContextLevel()).isEqualTo(60);
        assertThat(dryRun.getSell().getContextLevel()).isEqualTo(40);
    }

    @Test
    void theSecondDryRunTradesTheH8PairUnderItsOwnNameAndFile() {
        AccumulationDryRunH8Properties h8 = new AccumulationDryRunH8Properties();

        assertThat(h8.isEnabled()).isFalse();
        assertThat(h8.getVariant()).isEqualTo("H8");
        assertThat(h8.getMessagePrefix()).isEqualTo("H8 · ");
        assertThat(h8.getStateFile()).isEqualTo("accumulation-h8-floor-budget.json")
                .isNotEqualTo(new AccumulationDryRunProperties().getStateFile());
        assertThat(List.of(h8.getBuy().getContext(), h8.getBuy().getWindow(), h8.getBuy().getEntry())).containsExactly("H8", "M10", "M5");
        assertThat(List.of(h8.getSell().getContext(), h8.getSell().getWindow(), h8.getSell().getEntry())).containsExactly("H12", "M10", "M5");
        assertThat(List.of(h8.getBuy().getContextLevel(), h8.getBuy().getWindowLevel(), h8.getSell().getContextLevel(),
                h8.getSell().getWindowLevel())).containsExactly(50.0, 50.0, 50.0, 40.0);
        // the same plan as the first one
        assertThat(h8.getTargetPrice()).isEqualTo(new AccumulationDryRunProperties().getTargetPrice());
        assertThat(h8.getBasePositionShare()).isEqualTo(new AccumulationDryRunProperties().getBasePositionShare());
    }

    @Test
    void theSecondDryRunsMessagesCarryItsPrefixAndTheFirstOnesDoNot() {
        MarketDataConfig config = new MarketDataConfig(properties("BTC", "BTCUSD"));
        FakeNotificationPublisher publisher = new FakeNotificationPublisher();
        AccumulationDryRunH8Properties h8 = new AccumulationDryRunH8Properties();
        h8.setEnabled(true);
        h8.setStateFile(dir.resolve("h8.json").toString());

        start(config.accumulationDryRun(h8, NO_HISTORY, publisher), Timeframe.M5, Timeframe.H8, Timeframe.H12);
        start(config.accumulationDryRun(dryRun("BTCUSD"), NO_HISTORY, publisher), Timeframe.M5, Timeframe.M15, Timeframe.H4, Timeframe.D1);

        assertThat(publisher.sent()).hasSize(2);
        assertThat(publisher.sent().get(0)).startsWith("H8 · 🧪 Akumulacja na sucho").contains("kupno H8>M10>M5, sprzedaż H12>M10>M5");
        assertThat(publisher.sent().get(1)).startsWith("🧪 Akumulacja na sucho").contains("kupno H4>M15>M5");
    }

    @Test
    void aSilentDryRunSendsNothing() {
        MarketDataConfig config = new MarketDataConfig(properties("BTC", "BTCUSD"));
        FakeNotificationPublisher publisher = new FakeNotificationPublisher();
        AccumulationDryRunH8Properties h8 = new AccumulationDryRunH8Properties();
        h8.setEnabled(true);
        h8.setNotify(false);
        h8.setStateFile(dir.resolve("h8.json").toString());

        start(config.accumulationDryRun(h8, NO_HISTORY, publisher), Timeframe.M5, Timeframe.H8, Timeframe.H12);

        assertThat(publisher.sent()).isEmpty();
    }

    @Test
    void prodRunsBothDryRunsOnBtcWithTheirOwnFiles() throws Exception {
        var sources = new org.springframework.boot.env.YamlPropertySourceLoader().load("application-prod.yml",
                new org.springframework.core.io.ClassPathResource("application-prod.yml"));
        var binder = new org.springframework.boot.context.properties.bind.Binder(
                org.springframework.boot.context.properties.source.ConfigurationPropertySources.from(sources));
        AccumulationDryRunProperties h4 = binder.bindOrCreate("accumulation.dry-run", AccumulationDryRunProperties.class);
        AccumulationDryRunH8Properties h8 = binder.bindOrCreate("accumulation.dry-run-h8", AccumulationDryRunH8Properties.class);

        assertThat(h4.isEnabled()).isTrue();
        assertThat(h8.isEnabled()).isTrue();
        assertThat(h4.getVariant()).isEqualTo("H4");
        assertThat(h8.getVariant()).isEqualTo("H8");
        assertThat(h4.getStateFile()).isEqualTo("accumulation-floor-budget.json");
        assertThat(h8.getStateFile()).isEqualTo("accumulation-h8-floor-budget.json");
        assertThat(h8.getSymbol()).isEqualTo(h4.getSymbol()).isEqualTo("BTCUSD");
        assertThat(h4.getBuy().getContext()).isEqualTo("H4");
        assertThat(h8.getBuy().getWindow()).isEqualTo("M10");
        assertThat(h8.getMessagePrefix()).isEqualTo("H8 · ");
        assertThat(h8.isNotify()).isTrue();
    }

    @Test
    void theTaoOverlayDefaultsAreThePlanOfPart329() {
        AccumulationOverlayDryRunProperties tao = new AccumulationOverlayDryRunProperties();

        assertThat(tao.isEnabled()).isFalse();
        assertThat(tao.getVariant()).isEqualTo("TAO");
        assertThat(tao.getMessagePrefix()).isEqualTo("TAO · ");
        assertThat(tao.getSymbol()).isEqualTo("TAOBUSD");
        assertThat(List.of(tao.getStartCapital(), tao.getMaxLeverage(), tao.getPacketShare(), tao.getTakeProfitPct(),
                tao.getMaintenanceMargin())).containsExactly(1000.0, 1.25, 0.25, 5.0, 0.10);
        assertThat(List.of(tao.getBuy().getContext(), tao.getBuy().getWindow(), tao.getBuy().getEntry())).containsExactly("H8", "M10", "M5");
        assertThat(List.of(tao.getSell().getContext(), tao.getSell().getWindow(), tao.getSell().getEntry())).containsExactly("D2", "M10", "M5");
        assertThat(List.of(tao.getBuy().getContextLevel(), tao.getBuy().getWindowLevel(), tao.getSell().getContextLevel(),
                tao.getSell().getWindowLevel())).containsExactly(60.0, 50.0, 30.0, 40.0);
    }

    @Test
    void theTaoOverlayStartsWithItsPrefixAndBuysTheCoreAtTheFirstPrice() {
        MarketDataConfig config = new MarketDataConfig(properties("TAO", "TAOBUSD"));
        FakeNotificationPublisher publisher = new FakeNotificationPublisher();
        AccumulationOverlayDryRunProperties tao = new AccumulationOverlayDryRunProperties();
        tao.setEnabled(true);
        tao.setStateFile(dir.resolve("tao.json").toString());
        var service = config.overlayDryRun(tao, NO_HISTORY, publisher);
        java.time.Instant open = java.time.Instant.parse("2026-12-14T10:00:00Z");

        for (Timeframe tf : List.of(Timeframe.M5, Timeframe.H8, Timeframe.D2)) {
            service.warmUp(new Symbol("TAOBUSD"), tf, List.of());
        }
        assertThat(publisher.sent()).isEmpty();   // no price yet, no core
        service.onClosed(new pl.tradeengine.domain.model.candle.Candle(new Symbol("TAOBUSD"), Timeframe.M5, open,
                java.math.BigDecimal.valueOf(150), java.math.BigDecimal.valueOf(151), java.math.BigDecimal.valueOf(149),
                java.math.BigDecimal.valueOf(150), java.math.BigDecimal.ZERO));

        assertThat(publisher.sent()).singleElement().asString().startsWith("TAO · 🧪 HODL + nakładka na sucho · TAOBUSD")
                .contains("kupione po 150,00");
        assertThat(java.nio.file.Files.exists(dir.resolve("tao.json"))).isTrue();
    }

    @Test
    void theTaoOverlayOnAMarketThatIsNotCollectedStopsTheStart() {
        MarketDataConfig config = new MarketDataConfig(properties("BTC", "BTCUSD"));
        AccumulationOverlayDryRunProperties tao = new AccumulationOverlayDryRunProperties();
        tao.setEnabled(true);

        assertThatThrownBy(() -> config.overlayDryRun(tao, NO_HISTORY, new FakeNotificationPublisher()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("TAOBUSD");
    }

    @Test
    void twoEnabledRunsOnOneStateFileStopTheStart() {
        AccumulationOverlayDryRunProperties tao = new AccumulationOverlayDryRunProperties();
        tao.setEnabled(true);
        AccumulationDryRunH8Properties h8 = new AccumulationDryRunH8Properties();
        h8.setEnabled(true);
        AccumulationDryRunProperties h4 = new AccumulationDryRunProperties();
        h4.setEnabled(true);

        MarketDataConfig.checkStateFiles(h4, h8, tao);   // the defaults differ
        tao.setStateFile("./" + h8.getStateFile());
        assertThatThrownBy(() -> MarketDataConfig.checkStateFiles(h4, h8, tao))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("wspólnego pliku stanu");
        h8.setEnabled(false);
        MarketDataConfig.checkStateFiles(h4, h8, tao);   // a disabled run's file does not count
    }

    @Test
    void prodRunsTheTaoOverlayOnItsOwnFile() throws Exception {
        var sources = new org.springframework.boot.env.YamlPropertySourceLoader().load("application-prod.yml",
                new org.springframework.core.io.ClassPathResource("application-prod.yml"));
        var binder = new org.springframework.boot.context.properties.bind.Binder(
                org.springframework.boot.context.properties.source.ConfigurationPropertySources.from(sources));
        AccumulationOverlayDryRunProperties tao = binder.bindOrCreate("accumulation.overlay-tao", AccumulationOverlayDryRunProperties.class);
        List<MarketDataProperties.MarketEntry> markets = binder.bindOrCreate("market-data", MarketDataProperties.class)
                .getHyperliquid().getMarkets();

        assertThat(tao.isEnabled()).isTrue();
        assertThat(tao.getSymbol()).isEqualTo("TAOBUSD");
        assertThat(markets).anySatisfy(m -> assertThat(m.getSymbol()).isEqualTo("TAOBUSD"));
        assertThat(tao.getStateFile()).isEqualTo("accumulation-tao-overlay.json");
        assertThat(tao.getTakeProfitPct()).isEqualTo(5);
        assertThat(tao.isNotify()).isTrue();
    }

    /** An empty warm-up of every collected interval: enough to go live and send the start message. */
    private static void start(AccumulationDryRunService service, Timeframe... collected) {
        for (Timeframe tf : collected) {
            service.warmUp(new Symbol("BTCUSD"), tf, List.of());
        }
    }

    private AccumulationDryRunProperties dryRun(String symbol) {
        AccumulationDryRunProperties p = new AccumulationDryRunProperties();
        p.setEnabled(true);
        p.setSymbol(symbol);
        p.setStateFile(dir.resolve("state-" + symbol + ".json").toString());
        return p;
    }

    private static MarketDataProperties properties(String coin, String symbol) {
        MarketDataProperties.MarketEntry entry = new MarketDataProperties.MarketEntry();
        entry.setCoin(coin);
        entry.setSymbol(symbol);
        MarketDataProperties p = new MarketDataProperties();
        p.getHyperliquid().setMarkets(List.of(entry));
        return p;
    }
}
