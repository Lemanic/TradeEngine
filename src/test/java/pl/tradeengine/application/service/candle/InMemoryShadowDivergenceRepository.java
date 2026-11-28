package pl.tradeengine.application.service.candle;

import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Ta sama semantyka co adapter JPA: unikalnosc po (symbol, interwal, kierunek, swieca), okno
 * {@code findByDirectionSince} WYLACZNE od {@code since} — inaczej niz InMemoryDivergenceRepository
 * z backtestu (patrz tabela "Where fakes disagree" w CLAUDE.md).
 */
public class InMemoryShadowDivergenceRepository implements ShadowDivergenceRepository {

    private final List<ShadowDivergence> rows = new ArrayList<>();
    private long nextId = 1;

    @Override
    public ShadowDivergence save(ShadowDivergence d) {
        for (ShadowDivergence existing : rows) {
            if (existing.symbol().equals(d.symbol()) && existing.timeframe() == d.timeframe()
                    && existing.direction() == d.direction() && existing.candleCloseTime().equals(d.candleCloseTime())) {
                return existing;
            }
        }
        ShadowDivergence saved = d.withId(nextId++);
        rows.add(saved);
        return saved;
    }

    @Override
    public List<ShadowDivergence> findByDirectionSince(Symbol symbol, Timeframe timeframe, Direction direction,
                                                       Instant since) {
        return rows.stream()
                .filter(d -> d.symbol().equals(symbol) && d.timeframe() == timeframe && d.direction() == direction)
                .filter(d -> d.candleCloseTime().isAfter(since))
                .sorted(Comparator.comparing(ShadowDivergence::candleCloseTime))
                .toList();
    }

    public List<ShadowDivergence> all() {
        return List.copyOf(rows);
    }
}
