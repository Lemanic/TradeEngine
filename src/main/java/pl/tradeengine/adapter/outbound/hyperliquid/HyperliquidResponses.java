package pl.tradeengine.adapter.outbound.hyperliquid;

import java.math.BigDecimal;
import java.util.List;

/**
 * The slices of Hyperliquid's {@code /info} responses this module needs. Numbers arrive as
 * decimal strings and Jackson converts them to {@link BigDecimal} without going through a
 * {@code double}.
 */
public final class HyperliquidResponses {

    private HyperliquidResponses() {}

    /**
     * Perp account. {@code accountValue} is the account's equity in USD <em>after</em> unrealised
     * PnL — not a token balance, which is why it needs its own treatment when mapped to a holding.
     */
    public record ClearinghouseState(MarginSummary marginSummary, List<AssetPosition> assetPositions) {}

    public record MarginSummary(BigDecimal accountValue) {}

    /** Jedna pozycja perp; {@code type} to {@code "oneWay"} — Hyperliquid nie ma trybu hedge. */
    public record AssetPosition(String type, Position position) {}

    /**
     * {@code szi} ma znak: dodatni long, ujemny short, w jednostkach rynku ({@code kPEPE} w tysiącach).
     * {@code entryPx} to średnia cena wejścia w tych samych jednostkach.
     */
    public record Position(String coin, BigDecimal szi, BigDecimal entryPx, BigDecimal unrealizedPnl) {}

    /**
     * Słownik rynków perp. <b>Indeks w {@code universe} to numer rynku w zleceniu</b> ({@code "a"}) — i jest inny na
     * testnecie niż na mainnecie (BTC 3 i 0, ETH 4 i 1, sprawdzone 2026-12-19), więc zawsze czytany, nigdy wpisany.
     * {@code szDecimals} ogranicza miejsca po przecinku wielkości zlecenia, a pośrednio ceny ({@code 6 − szDecimals}).
     */
    public record PerpMeta(List<PerpAsset> universe) {}

    public record PerpAsset(String name, Integer szDecimals, Integer maxLeverage, Boolean isDelisted) {}

    /** Spot balances. {@code total} includes amounts held against open orders. */
    public record SpotClearinghouseState(List<SpotBalance> balances) {}

    public record SpotBalance(String coin, Integer token, BigDecimal total) {}

    /** Staking. {@code delegated} is the amount currently delegated to validators. */
    public record DelegatorSummary(BigDecimal delegated) {}

    /**
     * Jedna świeca z {@code candleSnapshot} albo z kanału {@code candle} WebSocketu — oba podają
     * ten sam obiekt.
     *
     * <p>{@code t} to otwarcie, {@code T} — ostatnia milisekunda świecy (otwarcie + długość − 1).
     * {@code s} to coin ({@code "BTC"}, {@code "xyz:XYZ100"}), {@code i} — interwał ({@code "5m"}),
     * {@code n} — liczba transakcji. Ceny i wolumen przychodzą jako napisy dziesiętne.
     */
    public record CandleEntry(Long t, Long T, String s, String i,
                              BigDecimal o, BigDecimal c, BigDecimal h, BigDecimal l,
                              BigDecimal v, Long n) {}

    /**
     * Jeden zrealizowany fill z {@code userFills}/{@code userFillsByTime}.
     *
     * <p>Wszystkie pola są obiektami, nie primitywami, bo API pomija te, które są puste
     * ({@code builderFee} przy zerowej prowizji buildera) — a brakujący {@code tid} albo
     * {@code time} oznacza wiersz, którego nie wolno uznać za obsłużony.
     *
     * <p>{@code side} to {@code "B"} (kupno) albo {@code "A"} (sprzedaż). {@code dir} opisuje to
     * samo słowami i bogaciej: {@code Open Long}, {@code Reduce Short}, {@code Buy}, {@code Sell}.
     * {@code coin} dla perpa jest tickerem, dla spotu indeksem w postaci {@code "@107"}.
     */
    public record Fill(Long tid,
                       Long time,
                       String coin,
                       BigDecimal px,
                       BigDecimal sz,
                       String side,
                       String dir,
                       BigDecimal closedPnl,
                       BigDecimal fee,
                       String feeToken,
                       Long oid) {}

    /**
     * Stan jednego zlecenia z {@code orderStatus}. Fill nie mówi, jakim zleceniem powstał, a tylko
     * po tym da się odróżnić kliknięty market od limitu, który zrealizował się sam.
     *
     * <p>{@code status} to {@code "order"}, gdy zlecenie się znalazło, albo {@code "unknownOid"} —
     * wtedy {@code order} jest {@code null}. Pole {@code order.order} nie jest pomyłką: API
     * zagnieżdża szczegóły zlecenia obok jego statusu ({@code "filled"}, {@code "canceled"}).
     */
    public record OrderStatus(String status, OrderStatusEntry order) {}

    public record OrderStatusEntry(OrderDetails order, String status) {}

    /**
     * {@code orderType} to {@code Market}, {@code Limit}, {@code Stop Market},
     * {@code Take Profit Market} itd. {@code tif} dla zlecenia z interfejsu giełdy to
     * {@code FrontendMarket}; zlecenie złożone przez API ma {@code Ioc}/{@code Gtc}, a TP/SL
     * {@code null}.
     */
    public record OrderDetails(Long oid, String orderType, String tif) {}

    /**
     * Słownik rynków spot. Potrzebny tylko po to, żeby {@code "@107"} z filla zamienić na
     * czytelnego tickera: {@code universe[].name} równe {@code "@107"} wskazuje przez
     * {@code tokens[0]} na indeks tokena w {@code tokens[]}.
     */
    public record SpotMeta(List<SpotUniverseEntry> universe, List<SpotTokenMeta> tokens) {}

    public record SpotUniverseEntry(String name, List<Integer> tokens, Integer index) {}

    public record SpotTokenMeta(String name, Integer index) {}
}
