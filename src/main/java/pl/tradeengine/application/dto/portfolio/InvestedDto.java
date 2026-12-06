package pl.tradeengine.application.dto.portfolio;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(name = "Invested", description = """
        Wpłacony kapitał i wynik względem niego, w walucie zapytania. Wpłaty są trzymane jako dwie
        sumy, w PLN i w USD; suma w drugiej walucie jest przeliczana kursem z tego samego snapshotu
        (total_pln / total_usd), czyli bieżącym, nie z dnia wpłaty.""")
public record InvestedDto(

        @Schema(description = "Wpłacony kapitał netto (wpłaty minus wypłaty).",
                example = "40000.00", requiredMode = Schema.RequiredMode.REQUIRED)
        BigDecimal value,

        @Schema(description = "total − value; pct w punktach procentowych względem value.",
                requiredMode = Schema.RequiredMode.REQUIRED)
        ChangeDto pnl
) {}
