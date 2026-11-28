package pl.tradeengine.application.service;

import pl.tradeengine.domain.model.SignalSource;

import java.util.Objects;

/**
 * Skąd aplikacja bierze każdy typ sygnału — przełącznik migracji z TradingView
 * ({@code market-data.signals}, {@code docs/tradingview-to-hyperliquid.md}).
 *
 * <ul>
 *     <li>{@code divergences} — {@code /divergence} z TV albo dywergencje Wavetrend DZ ze świec;</li>
 *     <li>{@code momentumPriceFvg} — {@code /momentum}, {@code /price} i {@code /fvg} razem: strefy
 *     z TV sprawdzane cenami z Hyperliquid (albo odwrotnie) dawałyby dotknięcia i wypełnienia na
 *     pomieszanych danych, więc te trzy przełącza się jednym słowem.</li>
 * </ul>
 *
 * <p>Typ ustawiony na {@link SignalSource#HL}: webhook TV jest przyjmowany (202) i ignorowany, a
 * sygnały liczy aplikacja. Alerty na TV mogą więc zostać, a powrót to zmiana jednego słowa.
 */
public record SignalSources(SignalSource divergences, SignalSource momentumPriceFvg) {

    public SignalSources {
        Objects.requireNonNull(divergences, "divergences");
        Objects.requireNonNull(momentumPriceFvg, "momentumPriceFvg");
    }

    public static SignalSources allFromTradingView() {
        return new SignalSources(SignalSource.TV, SignalSource.TV);
    }

    public boolean anyFromHyperliquid() {
        return divergences == SignalSource.HL || momentumPriceFvg == SignalSource.HL;
    }
}
