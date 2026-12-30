package pl.tradeengine.adapter.inbound;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import pl.tradeengine.application.dto.portfolio.ApiErrorResponse;
import pl.tradeengine.application.dto.portfolio.MarketOverviewResponse;
import pl.tradeengine.application.service.portfolio.MarketPriceService;
import pl.tradeengine.domain.model.portfolio.HistoryRange;

/**
 * Zakładka „Rynek” dashboardu. Pod {@code /api/portfolio}, bo tę ścieżkę obejmuje już Cloudflare
 * Access hosta portfela — nowa ścieżka obok wymagałaby nowej polityki.
 */
@RestController
@RequestMapping("/api/portfolio")
@Tag(name = "Portfolio", description = "Wartość portfela krypto: stan bieżący i historia.")
public class MarketPriceController {

    private final MarketPriceService service;

    public MarketPriceController(MarketPriceService service) {
        this.service = service;
    }

    @Operation(summary = "Ceny rynkowe: cena, wykres, ATH i ostatni dołek",
            description = "Zawsze w USD, z kontraktów Hyperliquid. Liczone przy każdym zapytaniu, "
                    + "więc nowy dołek albo nowe ATH widać od razu.")
    @ApiResponse(responseCode = "200", description = "Aktywa z danymi; może być pusto")
    @ApiResponse(responseCode = "400", description = "Brak albo nieznany range",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ApiErrorResponse.class)))
    @GetMapping("/market")
    public MarketOverviewResponse market(
            @Parameter(description = "Zakres wykresu", required = true,
                    schema = @Schema(implementation = HistoryRange.class))
            @RequestParam(required = false) String range) {

        return MarketOverviewResponse.from(service.overview(parseRange(range)));
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiErrorResponse> onBadRequest(BadRequestException e) {
        return ResponseEntity.badRequest().body(new ApiErrorResponse(e.code(), e.getMessage()));
    }

    private static HistoryRange parseRange(String range) {
        if (range == null || range.isBlank()) {
            throw new BadRequestException("missing_range",
                    "Parametr range jest wymagany. Dozwolone: " + HistoryRange.codes());
        }
        return HistoryRange.fromCode(range)
                .orElseThrow(() -> new BadRequestException("invalid_range",
                        "Nieznany range '" + range + "'. Dozwolone: " + HistoryRange.codes()));
    }
}
