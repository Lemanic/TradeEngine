package pl.tradeengine.domain.model;

/**
 * Skąd przyszedł sygnał, z którego powstał alert — pierwsze słowo każdej wiadomości strategii.
 *
 * <p>{@link #TV} — webhook TradingView; {@link #HL} — policzony w aplikacji ze świec Hyperliquid
 * (migracja z TradingView, {@code docs/tradingview-to-hyperliquid.md}). Alert dziedziczy źródło
 * zdarzenia, które go wywołało: dotknięcie strefy FVG ceną z Hyperliquid daje {@code HL ·}, nawet
 * jeśli strategia sięga przy tym po zapisane wcześniej sygnały.
 */
public enum SignalSource {
    TV("TV · "),
    HL("HL · ");

    private final String prefix;

    SignalSource(String prefix) {
        this.prefix = prefix;
    }

    public String prefix() {
        return prefix;
    }

    /** Ta sama treść z przedrostkiem źródła. */
    public AlertToSend label(AlertToSend alert) {
        return new AlertToSend(alert.getSymbol(), alert.getDirection(), alert.getScenarioName(), alert.getTimeframe(),
                alert.getEntryPrice(), alert.getStopLoss(), alert.getTakeProfit(), prefix + alert.getDescription(),
                alert.getTimestamp());
    }
}
