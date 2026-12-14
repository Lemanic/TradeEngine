package pl.tradeengine.domain.port.accumulation;

import pl.tradeengine.domain.accumulation.OverlayLedger;

import java.util.Optional;

/** Where the HODL-plus-overlay dry run's virtual account survives restarts. */
public interface OverlayLedgerStore {

    /** Empty on the very first start. */
    Optional<OverlayLedger.State> load();

    /** Must not throw: a failed save is logged, the next one carries the same state again. */
    void save(OverlayLedger.State state);
}
