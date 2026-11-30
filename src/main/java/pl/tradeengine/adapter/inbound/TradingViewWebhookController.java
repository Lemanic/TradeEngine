package pl.tradeengine.adapter.inbound;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import pl.tradeengine.application.dto.DivergenceAlertDto;
import pl.tradeengine.application.dto.FvgAlertDto;
import pl.tradeengine.application.dto.MomentumAlertDto;
import pl.tradeengine.application.dto.PriceUpdateDto;
import pl.tradeengine.application.service.SignalSources;
import pl.tradeengine.application.service.WebhookProcessingService;
import pl.tradeengine.domain.model.SignalSource;


@Slf4j
@RestController
@RequestMapping("/webhooks")
public class TradingViewWebhookController {

    private final WebhookProcessingService webhookProcessingService;
    private final SignalSources signalSources;

    public TradingViewWebhookController(WebhookProcessingService webhookProcessingService, SignalSources signalSources) {
        this.webhookProcessingService = webhookProcessingService;
        this.signalSources = signalSources;
    }

    /**
     * Typ przełączony na Hyperliquid: webhook przyjęty (202 — TradingView nie ma czego ponawiać),
     * ale nic się nie zapisuje i nic nie idzie do strategii; sygnał liczy aplikacja ze świec.
     */
    private boolean ignored(SignalSource source, String type, Object dto) {
        if (source != SignalSource.HL) {
            return false;
        }
        log.info("Webhook {} pominiety — zrodlo ustawione na HL: {}", type, dto);
        return true;
    }

    @PostMapping("/fvg")
    public ResponseEntity<Void> fvg(@RequestBody FvgAlertDto dto) {
        if (ignored(signalSources.momentumPriceFvg(), "/fvg", dto)) {
            return ResponseEntity.accepted().build();
        }
        try {
            webhookProcessingService.handleFvg(dto);
            return ResponseEntity.accepted().build();
        } catch (Exception e) {
            log.error("Error processing FVG alert {}: {}", dto, e.getMessage(), e);
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/divergence")
    public ResponseEntity<Void> divergence(@RequestBody DivergenceAlertDto dto) {
        if (ignored(signalSources.divergences(), "/divergence", dto)) {
            return ResponseEntity.accepted().build();
        }
        try {
            webhookProcessingService.handleDivergence(dto);
            return ResponseEntity.accepted().build();
        } catch (Exception e) {
            log.error("Error processing divergence alert {}: {}", dto, e.getMessage(), e);
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/price")
    public ResponseEntity<Void> price(@RequestBody PriceUpdateDto dto) {
        if (ignored(signalSources.momentumPriceFvg(), "/price", dto)) {
            return ResponseEntity.accepted().build();
        }
        try {
            webhookProcessingService.handlePriceUpdate(dto);
            return ResponseEntity.accepted().build();
        } catch (Exception e) {
            log.error("Error processing price update {}: {}", dto, e.getMessage(), e);
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/momentum")
    public ResponseEntity<Void> momentum(@RequestBody MomentumAlertDto dto) {
        if (ignored(signalSources.momentumPriceFvg(), "/momentum", dto)) {
            return ResponseEntity.accepted().build();
        }
        log.info("Received Momentum Alert: {}", dto);
        try {
            webhookProcessingService.handleMomentumAlert(dto);
            return ResponseEntity.accepted().build();
        } catch (Exception e) {
            log.error("Error processing momentum alert {}: {}", dto, e.getMessage(), e);
            return ResponseEntity.badRequest().build();
        }
    }


}
