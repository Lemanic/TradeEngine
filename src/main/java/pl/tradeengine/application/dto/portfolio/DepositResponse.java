package pl.tradeengine.application.dto.portfolio;

import io.swagger.v3.oas.annotations.media.Schema;
import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;

import java.math.BigDecimal;
import java.time.Instant;

@Schema(name = "Deposit", description = "Suma wpłat netto w jednej walucie, wpisywana ręcznie.")
public record DepositResponse(

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        FiatCurrency currency,

        @Schema(description = "Wpłaty minus wypłaty w tej walucie.", example = "30000.00",
                requiredMode = Schema.RequiredMode.REQUIRED)
        BigDecimal amount,

        @Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Kiedy ostatnio zmieniono sumę; null, gdy nigdy jej nie ustawiono.",
                example = "2026-12-04T09:15:00Z")
        Instant updatedAt
) {

    public static DepositResponse from(Deposit deposit) {
        return new DepositResponse(deposit.currency(), PortfolioAmounts.plain(deposit.amount()),
                deposit.updatedAt());
    }
}
