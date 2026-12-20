package pl.tradeengine.application.service.pricealert;

import pl.tradeengine.domain.model.candle.Market;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Zamienia to, co użytkownik wpisał w komendzie, na rynek ze zbierania świec.
 *
 * <p>Nazwy w aplikacji są nazwami z TradingView i nie da się ich zgadnąć ({@code TAOBUSD},
 * {@code ASTER2USD}, {@code 005930}), więc rynek rozpoznaje się po kilku nazwach naraz, bez
 * względu na wielkość liter:
 * <ul>
 *     <li>coin z Hyperliquid ({@code btc}, {@code xyz:gold}) i coin bez prefiksu giełdy
 *     ({@code gold}, {@code smsn});</li>
 *     <li>dla rynków wycenianych za 1000 sztuk — coin bez {@code k} ({@code pepe}, {@code bonk});</li>
 *     <li>symbol w aplikacji ({@code btcusd}, {@code taobusd});</li>
 *     <li>potoczna nazwa indeksu ({@code nasdaq}, {@code nq}, {@code ndx} → {@code xyz:XYZ100});</li>
 *     <li>wpisana nazwa bez końcówki notowania ({@code btcusdt}, {@code antusdc.p}).</li>
 * </ul>
 * Nazwa, która pasuje do dwóch rynków, nie wskazuje żadnego — lepiej zapytać, niż ustawić alert
 * na nie ten rynek.
 */
public class MarketNames {

    private static final List<String> QUOTE_SUFFIXES = List.of(".p", "usdt", "usdc", "usd", "perp");

    /** Nazwy, których nie da się wyprowadzić z coina: XYZ100 to Nasdaq-100 na Hyperliquid. */
    private static final Map<String, List<String>> ALIASES = Map.of("xyz:xyz100", List.of("nasdaq", "nq", "ndx"));

    private final Map<String, Market> byName = new HashMap<>();
    private final Set<String> displayNames = new TreeSet<>();

    public MarketNames(List<Market> markets) {
        Set<String> ambiguous = new HashSet<>();
        for (Market market : markets) {
            for (String name : names(market)) {
                Market previous = byName.putIfAbsent(name, market);
                if (previous != null && !previous.equals(market)) {
                    ambiguous.add(name);
                }
            }
            displayNames.add(shortName(market));
        }
        ambiguous.forEach(byName::remove);
    }

    public Optional<Market> resolve(String input) {
        String name = input.trim().toLowerCase(Locale.ROOT);
        Market direct = byName.get(name);
        if (direct != null) {
            return Optional.of(direct);
        }
        String stripped = name;
        for (String suffix : QUOTE_SUFFIXES) {
            if (stripped.endsWith(suffix) && stripped.length() > suffix.length()) {
                stripped = stripped.substring(0, stripped.length() - suffix.length());
            }
        }
        return Optional.ofNullable(byName.get(stripped));
    }

    /** Krótkie nazwy wszystkich rynków, alfabetycznie — do podpowiedzi przy nieznanej nazwie. */
    public Set<String> displayNames() {
        return displayNames;
    }

    /** Nazwa rynku do wiadomości: coin bez prefiksu giełdy, wielkimi literami ({@code GOLD}, {@code KPEPE} → {@code PEPE}). */
    public static String shortName(Market market) {
        return bareCoin(market).toUpperCase(Locale.ROOT);
    }

    private static Set<String> names(Market market) {
        Set<String> names = new HashSet<>();
        String coin = market.coin().toLowerCase(Locale.ROOT);
        names.add(coin);
        String withoutDex = withoutDex(coin);
        names.add(withoutDex);
        names.add(bareCoin(market).toLowerCase(Locale.ROOT));
        names.add(market.symbol().code().toLowerCase(Locale.ROOT));
        names.addAll(ALIASES.getOrDefault(coin, List.of()));
        return names;
    }

    /** Coin bez prefiksu giełdy i — dla rynków za 1000 sztuk — bez {@code k}. */
    private static String bareCoin(Market market) {
        String coin = withoutDex(market.coin());
        boolean perThousand = market.priceMultiplier().compareTo(BigDecimal.ONE) != 0;
        if (perThousand && coin.length() > 1 && coin.charAt(0) == 'k') {
            return coin.substring(1);
        }
        return coin;
    }

    private static String withoutDex(String coin) {
        int colon = coin.indexOf(':');
        return colon >= 0 ? coin.substring(colon + 1) : coin;
    }
}
