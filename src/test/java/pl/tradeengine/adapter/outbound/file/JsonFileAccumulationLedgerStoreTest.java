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
        State state = new State(500, 1000, -250.5, 0.0123, 612.3, 7, 2, 31_250.5, 1, 3.75, false,
                Instant.parse("2026-12-12T00:00:00Z"), Instant.parse("2026-12-14T08:35:00Z"));

        new JsonFileAccumulationLedgerStore(file).save(state);

        assertThat(new JsonFileAccumulationLedgerStore(file).load()).contains(state);
        assertThat(Files.exists(dir.resolve("sub/state.json.tmp"))).isFalse();
    }

    @Test
    void aFileOfTheOldTwentyPercentRuleIsNotReadAsAFloorBudgetAccount() throws Exception {
        Path file = dir.resolve("state.json");
        Files.writeString(file, """
                {"startCapital":1000,"cash":-250.5,"btc":0.0123,"bought":0.02,"buys":7,"sells":2,
                 "startedAt":"2026-12-12T00:00:00Z","lastSignalAt":null}""");

        assertThatThrownBy(() -> new JsonFileAccumulationLedgerStore(file).load())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("usuń plik");
    }

    @Test
    void aBrokenFileStopsTheStartInsteadOfResettingTheAccount() throws Exception {
        Path file = dir.resolve("state.json");
        Files.writeString(file, "{ not json");

        assertThatThrownBy(() -> new JsonFileAccumulationLedgerStore(file).load())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("usuń plik");
    }

    @Test
    void aFloorBudgetFileIsNotReadAsAnOverlayAccountNorTheOtherWay() {
        Path floor = dir.resolve("floor.json");
        new JsonFileAccumulationLedgerStore(floor).save(State.start(500, Instant.parse("2026-12-12T00:00:00Z")));
        Path overlay = dir.resolve("overlay.json");
        new JsonFileOverlayLedgerStore(overlay).save(pl.tradeengine.domain.accumulation.OverlayLedger.State.start(1000, 150,
                Instant.parse("2026-12-14T00:00:00Z")));

        assertThatThrownBy(() -> new JsonFileOverlayLedgerStore(floor).load()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JsonFileAccumulationLedgerStore(overlay).load()).isInstanceOf(IllegalStateException.class);
        assertThat(new JsonFileOverlayLedgerStore(overlay).load()).isPresent();
    }
}
