package pl.tradeengine.application.dto.portfolio;

import io.swagger.v3.oas.annotations.media.Schema;
import pl.tradeengine.application.service.portfolio.MarketPriceService;
import pl.tradeengine.domain.model.portfolio.HistoryRange;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Odpowiedź {@code GET /api/portfolio/market}; kształt ustala docs/portfolio-api.md. */
@Schema(name = "MarketOverview", description = "Ceny rynkowe aktywów z zakładki Rynek, zawsze w USD.")
public record MarketOverviewResponse(
        @Schema(description = "Echo parametru zapytania.", requiredMode = Schema.RequiredMode.REQUIRED)
        HistoryRange range,
        @Schema(description = "Rozdzielczość wykresu.", example = "4h",
                allowableValues = {"15m", "1h", "4h", "1d", "1w"}, requiredMode = Schema.RequiredMode.REQUIRED)
        String interval,
        @Schema(description = "Zawsze USD — ceny pochodzą z kontraktów Hyperliquid.", example = "USD",
                allowableValues = {"USD"}, requiredMode = Schema.RequiredMode.REQUIRED)
        String currency,
        @Schema(description = "W kolejności z konfiguracji; aktywo bez żadnych świec jest pominięte.",
                requiredMode = Schema.RequiredMode.REQUIRED)
        List<MarketAssetDto> assets
) {

    public static MarketOverviewResponse from(MarketPriceService.Overview overview) {
        return new MarketOverviewResponse(overview.range(), overview.interval(), "USD",
                overview.assets().stream().map(MarketAssetDto::from).toList());
    }

    @Schema(name = "MarketAsset", description = "Jedno aktywo: cena, ATH, ostatni dołek i wykres.")
    public record MarketAssetDto(
            @Schema(example = "BTC", requiredMode = Schema.RequiredMode.REQUIRED)
            String asset,
            @Schema(example = "Bitcoin", requiredMode = Schema.RequiredMode.REQUIRED)
            String name,
            @Schema(description = "Najświeższa znana cena.", example = "44500.00",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal price,
            @Schema(description = "Kiedy ta cena była aktualna.", example = "2026-12-30T11:20:03Z",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            Instant priceAt,
            @Schema(description = "true: cena ze strumienia, nie starsza niż 2 minuty. false: zamknięcie "
                    + "ostatniej zapisanej świecy.", requiredMode = Schema.RequiredMode.REQUIRED)
            boolean live,
            @Schema(description = "Od pierwszego punktu wykresu do ceny; null, gdy wykres ma tylko cenę.",
                    nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
            ChangeDto change,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            MarketExtremeDto ath,
            @Schema(description = "Najniższa cena po ATH — dno ostatniej bessy.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            MarketExtremeDto low,
            @Schema(description = "Odległość ceny od ATH w punktach procentowych (≤ 0).", example = "-64.7049",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal fromAth,
            @Schema(description = "Odległość ceny od dołka w punktach procentowych (≥ 0).", example = "8.5366",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal fromLow,
            @Schema(description = "Pozycja ceny między dołkiem (0) a ATH (100); null, gdy ATH równa się dołkowi.",
                    example = "4.1138", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal lowToAth,
            @Schema(description = "Rosnąco po t; ostatni punkt to price w chwili priceAt.",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            List<MarketPointDto> points
    ) {
        static MarketAssetDto from(MarketPriceService.AssetOverview a) {
            ChangeDto change = a.change() == null ? null : new ChangeDto(a.change().abs(), a.change().pct());
            return new MarketAssetDto(a.asset(), a.name(), a.price(), a.priceAt(), a.live(), change,
                    new MarketExtremeDto(a.ath().value(), a.ath().at()),
                    new MarketExtremeDto(a.low().value(), a.low().at()),
                    a.fromAth(), a.fromLow(), a.lowToAth(),
                    a.points().stream().map(p -> new MarketPointDto(p.t(), p.value())).toList());
        }
    }

    @Schema(name = "MarketExtreme", description = "Skrajna cena i otwarcie świecy, w której padła "
            + "(dla świec dziennych północ UTC — pokazywać samą datę).")
    public record MarketExtremeDto(
            @Schema(example = "126080.00", requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal value,
            @Schema(example = "2025-10-06T00:00:00Z", requiredMode = Schema.RequiredMode.REQUIRED)
            Instant at
    ) {
    }

    @Schema(name = "MarketPoint", description = "Punkt wykresu ceny: zamknięcie świecy.")
    public record MarketPointDto(
            @Schema(description = "Koniec świecy.", example = "2026-11-30T12:00:00Z",
                    requiredMode = Schema.RequiredMode.REQUIRED)
            Instant t,
            @Schema(example = "46000.00", requiredMode = Schema.RequiredMode.REQUIRED)
            BigDecimal value
    ) {
    }
}
