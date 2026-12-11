package pl.tradeengine.domain.model.pricealert;

import java.time.Instant;
import java.util.Objects;

/**
 * Alert razem z tym, co się z nim stało — do odpowiedzi na {@code /del} alertu, który nie jest
 * już aktywny. {@code closedAt} to chwila odpalenia albo anulowania; {@code null} dla aktywnego.
 */
public record StoredPriceAlert(PriceAlert alert, PriceAlertStatus status, Instant closedAt) {

    public StoredPriceAlert {
        Objects.requireNonNull(alert, "alert");
        Objects.requireNonNull(status, "status");
    }
}
