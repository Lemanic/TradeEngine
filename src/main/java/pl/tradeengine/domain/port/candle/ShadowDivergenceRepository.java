package pl.tradeengine.domain.port.candle;

import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;

import java.time.Instant;
import java.util.List;

/** Dywergencje trybu cienia ({@code shadow_divergence}). Celowo osobny port niż {@code DivergenceRepository}. */
public interface ShadowDivergenceRepository {

    /**
     * Zapisuje dywergencję i zwraca ją z identyfikatorem. Ta sama (rynek, interwał, kierunek, świeca)
     * zapisana drugi raz nie dubluje się — wraca istniejąca.
     */
    ShadowDivergence save(ShadowDivergence divergence);

    /**
     * Dywergencje w danym kierunku potwierdzone <b>po</b> {@code since} (wyłącznie) — ta sama granica
     * co {@code DivergencePersistenceAdapter.findAllByDirectionSince}, żeby strategia w cieniu liczyła
     * okno dokładnie tak jak na danych z TV.
     */
    List<ShadowDivergence> findByDirectionSince(Symbol symbol, Timeframe timeframe, Direction direction, Instant since);
}
