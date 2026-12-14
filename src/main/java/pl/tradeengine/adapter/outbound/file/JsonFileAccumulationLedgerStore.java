package pl.tradeengine.adapter.outbound.file;

import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.port.accumulation.AccumulationLedgerStore;

import java.nio.file.Path;
import java.util.Optional;

/** The floor-budget dry run's account in a JSON file ({@link JsonStateFile}). */
public class JsonFileAccumulationLedgerStore implements AccumulationLedgerStore {

    private final JsonStateFile<AccumulationLedger.State> file;

    public JsonFileAccumulationLedgerStore(Path file) {
        this.file = new JsonStateFile<>(file, AccumulationLedger.State.class);
    }

    @Override
    public Optional<AccumulationLedger.State> load() {
        return file.load();
    }

    @Override
    public void save(AccumulationLedger.State state) {
        file.save(state);
    }
}
