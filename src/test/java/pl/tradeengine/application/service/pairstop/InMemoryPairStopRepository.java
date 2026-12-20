package pl.tradeengine.application.service.pairstop;

import pl.tradeengine.domain.model.pairstop.PairStop;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stopy w pamięci, z historią zmian poziomu i wynikiem z chwili końca — to, co ląduje w tabelach. */
public class InMemoryPairStopRepository implements PairStopRepository {

    public record Row(PairStop stop, PairStopStatus status, Instant closedAt, BigDecimal closedPnl) {
    }

    public record Change(long stopId, BigDecimal from, BigDecimal to, BigDecimal pnl, Instant at) {
    }

    private final Map<Long, Row> rows = new LinkedHashMap<>();
    private final List<Change> changes = new ArrayList<>();
    private long nextId = 1;
    private boolean failing;

    @Override
    public Optional<PairStop> findActive() {
        failIfAsked();
        return rows.values().stream()
                .filter(row -> row.status() == PairStopStatus.ACTIVE)
                .map(Row::stop)
                .reduce((first, second) -> second);
    }

    @Override
    public PairStop create(BigDecimal level, String longCoin, String shortCoin, BigDecimal pnl, Instant at) {
        failIfAsked();
        PairStop stop = new PairStop(nextId++, level, longCoin, shortCoin, at);
        rows.put(stop.id(), new Row(stop, PairStopStatus.ACTIVE, null, null));
        changes.add(new Change(stop.id(), null, level, pnl, at));
        return stop;
    }

    @Override
    public void changeLevel(long id, BigDecimal from, BigDecimal to, BigDecimal pnl, Instant at) {
        failIfAsked();
        Row row = rows.get(id);
        rows.put(id, new Row(row.stop().withLevel(to), row.status(), null, null));
        changes.add(new Change(id, from, to, pnl, at));
    }

    @Override
    public void close(long id, PairStopStatus status, Instant at, BigDecimal pnl) {
        failIfAsked();
        Row row = rows.get(id);
        rows.put(id, new Row(row.stop(), status, at, pnl));
    }

    public Row row(long id) {
        return rows.get(id);
    }

    public List<Change> changes() {
        return List.copyOf(changes);
    }

    public void failing(boolean failing) {
        this.failing = failing;
    }

    private void failIfAsked() {
        if (failing) {
            throw new IllegalStateException("baza nie odpowiada");
        }
    }
}
