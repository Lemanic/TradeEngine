package pl.tradeengine.adapter.outbound.persistence.pairstop;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.model.pairstop.PairStop;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;
import pl.tradeengine.domain.port.pairstop.PairStopRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Repository
public class PairStopPersistenceAdapter implements PairStopRepository {

    private final JpaPairStopRepository stops;
    private final JpaPairStopChangeRepository changes;

    public PairStopPersistenceAdapter(JpaPairStopRepository stops, JpaPairStopChangeRepository changes) {
        this.stops = stops;
        this.changes = changes;
    }

    /**
     * Najnowszy aktywny. Dwa aktywne nie powinny się zdarzyć (serwis kończy stary, zanim założy nowy),
     * ale gdyby jednak — liczy się ostatnio założony, jak przy ręcznym dopisaniu wiersza.
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<PairStop> findActive() {
        List<PairStopEntity> active = stops.findByStatusOrderByIdDesc(PairStopStatus.ACTIVE);
        return active.stream().findFirst().map(PairStopPersistenceAdapter::toDomain);
    }

    @Override
    @Transactional
    public PairStop create(BigDecimal level, String longCoin, String shortCoin, BigDecimal pnl, Instant at) {
        PairStopEntity entity = new PairStopEntity();
        entity.setLongCoin(longCoin);
        entity.setShortCoin(shortCoin);
        entity.setLevelUsd(level);
        entity.setStatus(PairStopStatus.ACTIVE);
        entity.setCreatedAt(at.atOffset(ZoneOffset.UTC));
        PairStopEntity saved = stops.save(entity);
        changes.save(change(saved.getId(), null, level, pnl, at));
        return toDomain(saved);
    }

    @Override
    @Transactional
    public void changeLevel(long id, BigDecimal from, BigDecimal to, BigDecimal pnl, Instant at) {
        PairStopEntity entity = require(id);
        entity.setLevelUsd(to);
        changes.save(change(id, from, to, pnl, at));
    }

    @Override
    @Transactional
    public void close(long id, PairStopStatus status, Instant at, BigDecimal pnl) {
        PairStopEntity entity = require(id);
        entity.setStatus(status);
        entity.setClosedAt(at.atOffset(ZoneOffset.UTC));
        entity.setClosedPnlUsd(pnl);
    }

    private PairStopEntity require(long id) {
        return stops.findById(id).orElseThrow(() -> new IllegalStateException("Brak SL pary #" + id));
    }

    private static PairStopChangeEntity change(long stopId, BigDecimal from, BigDecimal to, BigDecimal pnl,
                                               Instant at) {
        PairStopChangeEntity change = new PairStopChangeEntity();
        change.setPairStopId(stopId);
        change.setFromLevelUsd(from);
        change.setToLevelUsd(to);
        change.setPnlUsd(pnl);
        change.setChangedAt(at.atOffset(ZoneOffset.UTC));
        return change;
    }

    private static PairStop toDomain(PairStopEntity entity) {
        return new PairStop(entity.getId(), entity.getLevelUsd(), entity.getLongCoin(), entity.getShortCoin(),
                entity.getCreatedAt().toInstant());
    }
}
