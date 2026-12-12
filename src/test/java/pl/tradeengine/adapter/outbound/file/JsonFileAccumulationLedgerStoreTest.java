package pl.tradeengine.adapter.outbound.file;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.tradeengine.domain.accumulation.AccumulationLedger.State;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonFileAccumulationLedgerStoreTest {

    @TempDir
    Path dir;

    @Test
    void thereIsNothingBeforeTheFirstSave() {
        assertThat(new JsonFileAccumulationLedgerStore(dir.resolve("state.json")).load()).isEmpty();
    }

    @Test
    void whatIsSavedComesBackAfterARestart() {
        Path file = dir.resolve("sub/state.json");
        State state = new State(1000, -250.5, 0.0123, 0.02, 7, 2, Instant.parse("2026-12-12T00:00:00Z"),
                Instant.parse("2026-12-14T08:35:00Z"));

        new JsonFileAccumulationLedgerStore(file).save(state);

        assertThat(new JsonFileAccumulationLedgerStore(file).load()).contains(state);
        assertThat(Files.exists(dir.resolve("sub/state.json.tmp"))).isFalse();
    }

    @Test
    void aBrokenFileStopsTheStartInsteadOfResettingTheAccount() throws Exception {
        Path file = dir.resolve("state.json");
        Files.writeString(file, "{ not json");

        assertThatThrownBy(() -> new JsonFileAccumulationLedgerStore(file).load())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("usuń plik");
    }
}
