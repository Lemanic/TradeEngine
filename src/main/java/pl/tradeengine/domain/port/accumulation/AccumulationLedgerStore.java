package pl.tradeengine.domain.port.accumulation;

import pl.tradeengine.domain.accumulation.AccumulationLedger;

import java.util.Optional;

/** Where the dry run's virtual account survives restarts. */
public interface AccumulationLedgerStore {

    /** Empty on the very first start. */
    Optional<AccumulationLedger.State> load();

    /** Must not throw: a failed save is logged, the next one carries the same state again. */
    void save(AccumulationLedger.State state);
}
