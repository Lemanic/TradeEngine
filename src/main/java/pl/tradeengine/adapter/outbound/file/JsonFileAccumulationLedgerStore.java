package pl.tradeengine.adapter.outbound.file;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.accumulation.AccumulationLedger;
import pl.tradeengine.domain.port.accumulation.AccumulationLedgerStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * The dry run's virtual account in one small JSON file — deliberately not a table: a dry run should not need a schema
 * migration before a deploy (prod runs {@code ddl-auto: validate}). Written to a temporary file and moved over the
 * old one, so a crash mid-write leaves the previous state, not half a file.
 */
public class JsonFileAccumulationLedgerStore implements AccumulationLedgerStore {

    private static final Logger log = LoggerFactory.getLogger(JsonFileAccumulationLedgerStore.class);

    private final Path file;
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public JsonFileAccumulationLedgerStore(Path file) {
        this.file = file;
    }

    @Override
    public Optional<AccumulationLedger.State> load() {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(file.toFile(), AccumulationLedger.State.class));
        } catch (IOException e) {
            // A broken file must not silently restart the account from scratch.
            throw new IllegalStateException("Nie da się odczytać stanu akumulacji na sucho z " + file.toAbsolutePath()
                    + " — popraw albo usuń plik, żeby zacząć od nowa", e);
        }
    }

    @Override
    public void save(AccumulationLedger.State state) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), state);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.error("Nie zapisano stanu akumulacji na sucho do {}: {}", file.toAbsolutePath(), e.toString(), e);
        }
    }
}
