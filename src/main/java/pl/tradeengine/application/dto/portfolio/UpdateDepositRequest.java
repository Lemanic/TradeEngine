package pl.tradeengine.application.dto.portfolio;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(name = "UpdateDeposit", description = """
        Nowa suma wpłat netto w tej walucie — całość, nie przyrost. Wpłata to podniesienie sumy,
        wypłata jej obniżenie.""")
public record UpdateDepositRequest(

        @Schema(description = "Nieujemna, najwyżej dwa miejsca po przecinku.", example = "30000",
                requiredMode = Schema.RequiredMode.REQUIRED)
        BigDecimal amount
) {}
