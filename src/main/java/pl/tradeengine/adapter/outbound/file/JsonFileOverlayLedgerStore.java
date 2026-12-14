package pl.tradeengine.adapter.outbound.file;

import pl.tradeengine.domain.accumulation.OverlayLedger;
import pl.tradeengine.domain.port.accumulation.OverlayLedgerStore;

import java.nio.file.Path;
import java.util.Optional;

/** The HODL-plus-overlay dry run's account in a JSON file ({@link JsonStateFile}). */
public class JsonFileOverlayLedgerStore implements OverlayLedgerStore {

    private final JsonStateFile<OverlayLedger.State> file;

    public JsonFileOverlayLedgerStore(Path file) {
        this.file = new JsonStateFile<>(file, OverlayLedger.State.class);
    }

    @Override
    public Optional<OverlayLedger.State> load() {
        return file.load();
    }

    @Override
    public void save(OverlayLedger.State state) {
        file.save(state);
    }
}
