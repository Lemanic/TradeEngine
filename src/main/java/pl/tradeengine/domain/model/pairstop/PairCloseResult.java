package pl.tradeengine.domain.model.pairstop;

import java.math.BigDecimal;
import java.util.List;

/**
 * Wynik zamykania pary.
 *
 * @param closed    co giełda wykonała (może być kilka wpisów na nogę, gdy potrzebna była druga próba)
 * @param remaining co nadal jest otwarte według odczytu pozycji <em>po</em> zamykaniu — puste znaczy zamknięte.
 *                  {@code null}, gdy po zamykaniu nie udało się odczytać pozycji: wtedy nie wiadomo, i tak to
 *                  trzeba powiedzieć, a nie zgadywać
 * @param errors    odmowy giełdy i błędy po drodze, po polsku albo w brzmieniu giełdy
 * @param fees      prowizje zapłacone za te zamknięcia w USD (dodatnie), z wykonań na giełdzie; {@code null}, gdy
 *                  nie udało się ich odczytać w całości — wtedy lepiej nie podać nic niż część
 */
public record PairCloseResult(List<ClosedLeg> closed, List<PairLeg> remaining, List<String> errors, BigDecimal fees) {

    public PairCloseResult {
        closed = List.copyOf(closed);
        remaining = remaining == null ? null : List.copyOf(remaining);
        errors = List.copyOf(errors);
    }

    /** Bez prowizji (nieznane). */
    public PairCloseResult(List<ClosedLeg> closed, List<PairLeg> remaining, List<String> errors) {
        this(closed, remaining, errors, null);
    }

    public boolean fullyClosed() {
        return remaining != null && remaining.isEmpty();
    }

    public BigDecimal realizedPnl() {
        return closed.stream().map(ClosedLeg::pnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
