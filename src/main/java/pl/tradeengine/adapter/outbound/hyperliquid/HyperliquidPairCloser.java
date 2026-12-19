package pl.tradeengine.adapter.outbound.hyperliquid;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Filled;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Order;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.OrderResult;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Rejected;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidExchange.Tif;
import pl.tradeengine.adapter.outbound.hyperliquid.HyperliquidResponses.PerpAsset;
import pl.tradeengine.domain.model.pairstop.ClosedLeg;
import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.port.pairstop.PairCloser;
import pl.tradeengine.domain.port.pairstop.PairPositionSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Zamyka parę na Hyperliquid: obie nogi jednym wywołaniem {@code /exchange}, każda zleceniem <b>IOC reduce-only</b>
 * z limitem poślizgu od środka księgi. Potem odczyt pozycji: jeśli coś zostało (częściowe wykonanie, pusta księga
 * w granicy poślizgu), druga próba po świeżych cenach. Więcej prób nie ma — trzecia porażka to rynek, na którym
 * człowiek ma decydować, nie pętla.
 *
 * <ul>
 *   <li><b>Reduce-only</b>: zlecenie może tylko zmniejszyć pozycję. Gdyby noga zniknęła w międzyczasie (zamknięta
 *   ręcznie), giełda je odrzuci zamiast otworzyć pozycję w drugą stronę.</li>
 *   <li><b>IOC z limitem</b>: bierze z księgi do ceny granicznej, resztę anuluje — nie zostawia zlecenia w księdze
 *   i nie sprzeda po dowolnej cenie przy pustej księdze. Granica: środek ± {@code slippage}, zaokrąglona na
 *   niekorzyść (kupno w górę, sprzedaż w dół), żeby zaokrąglenie nie zawęziło poślizgu.</li>
 *   <li>Ceny i numery rynków z tej samej sieci co zlecenia ({@code baseUrl}) — testnet ma inne i jedno, i drugie.</li>
 * </ul>
 */
public class HyperliquidPairCloser implements PairCloser {

    private static final Logger log = LoggerFactory.getLogger(HyperliquidPairCloser.class);

    static final int ATTEMPTS = 2;

    private final HyperliquidClient info;
    private final HyperliquidExchange exchange;
    private final PairPositionSource positions;
    private final String baseUrl;
    private final String accountAddress;
    private final String vaultAddress;
    private final BigDecimal slippage;
    private final LongSupplier clockMillis;

    /**
     * @param accountAddress konto, na którym stoi para — tam giełda księguje wykonania (i ich prowizje)
     * @param vaultAddress   adres subkonta, gdy para jest na subkoncie, albo {@code null} dla konta, które zatwierdziło agenta
     * @param slippage       np. {@code 0.01} = 1% od środka księgi
     */
    public HyperliquidPairCloser(HyperliquidClient info, HyperliquidExchange exchange, PairPositionSource positions,
                                 String baseUrl, String accountAddress, String vaultAddress, BigDecimal slippage,
                                 LongSupplier clockMillis) {
        this.info = info;
        this.exchange = exchange;
        this.positions = positions;
        this.baseUrl = baseUrl;
        this.accountAddress = accountAddress;
        this.vaultAddress = vaultAddress;
        this.slippage = slippage;
        this.clockMillis = clockMillis;
    }

    @Override
    public PairCloseResult close(List<PairLeg> legs) {
        Set<String> coins = legs.stream().map(PairLeg::coin).collect(Collectors.toSet());
        Map<String, Integer> assetByCoin = new HashMap<>();
        Map<String, Integer> szDecimalsByCoin = new HashMap<>();
        List<PerpAsset> universe = info.perpMeta(baseUrl).universe();
        for (int index = 0; index < universe.size(); index++) {
            PerpAsset asset = universe.get(index);
            if (coins.contains(asset.name())) {
                assetByCoin.put(asset.name(), index);
                szDecimalsByCoin.put(asset.name(), asset.szDecimals());
            }
        }

        long startedAt = clockMillis.getAsLong();
        List<ClosedLeg> closed = new ArrayList<>();
        Map<Long, BigDecimal> filledByOid = new HashMap<>();
        List<String> errors = new ArrayList<>();
        List<PairLeg> open = legs.stream().filter(PairLeg::isOpen).toList();
        for (int attempt = 1; attempt <= ATTEMPTS && !open.isEmpty(); attempt++) {
            send(open, assetByCoin, szDecimalsByCoin, closed, filledByOid, errors);
            try {
                open = positions.positions().stream()
                        .filter(PairLeg::isOpen)
                        .filter(leg -> coins.contains(leg.coin()))
                        .toList();
            } catch (RuntimeException e) {
                errors.add("odczyt pozycji po zamknieciu: " + e.getMessage());
                return new PairCloseResult(closed, null, errors, fees(filledByOid, startedAt));
            }
            if (!open.isEmpty()) {
                log.warn("Zamykanie pary, proba {}/{}: nadal otwarte {}", attempt, ATTEMPTS, open);
            }
        }
        return new PairCloseResult(closed, open, errors, fees(filledByOid, startedAt));
    }

    /**
     * Prowizje z wykonań tych zleceń — odpowiedź {@code /exchange} ich nie podaje, a stawka zależy od progu obrotu i
     * zniżek konta, więc nie da się jej policzyć z góry. Tylko gdy wykonania pokrywają całą wykonaną wielkość
     * każdego zlecenia; inaczej {@code null} (np. giełda jeszcze ich nie pokazała), bo część prowizji udawałaby całość.
     */
    private BigDecimal fees(Map<Long, BigDecimal> filledByOid, long startedAt) {
        if (filledByOid.isEmpty()) {
            return BigDecimal.ZERO;
        }
        try {
            Map<Long, BigDecimal> sizeByOid = new HashMap<>();
            BigDecimal fees = BigDecimal.ZERO;
            // startTime jest włącznie; minuta zapasu na różnicę zegarów — po oid i tak liczą się tylko nasze zlecenia.
            for (HyperliquidResponses.Fill fill : info.userFillsByTime(baseUrl, accountAddress, startedAt - 60_000)) {
                if (fill.oid() != null && filledByOid.containsKey(fill.oid()) && fill.fee() != null && fill.sz() != null) {
                    sizeByOid.merge(fill.oid(), fill.sz(), BigDecimal::add);
                    fees = fees.add(fill.fee());
                }
            }
            for (Map.Entry<Long, BigDecimal> filled : filledByOid.entrySet()) {
                BigDecimal seen = sizeByOid.get(filled.getKey());
                if (seen == null || seen.compareTo(filled.getValue()) != 0) {
                    log.warn("Prowizje zamkniecia niepelne: zlecenie {} wykonane {}, w fillach {}", filled.getKey(),
                            filled.getValue(), seen);
                    return null;
                }
            }
            return fees;
        } catch (RuntimeException e) {
            log.warn("Nie udalo sie odczytac prowizji zamkniecia: {}", e.toString());
            return null;
        }
    }

    private void send(List<PairLeg> open, Map<String, Integer> assetByCoin, Map<String, Integer> szDecimalsByCoin,
                      List<ClosedLeg> closed, Map<Long, BigDecimal> filledByOid, List<String> errors) {
        Map<String, String> mids;
        try {
            mids = info.allMids(baseUrl);
        } catch (RuntimeException e) {
            errors.add("ceny do zamkniecia: " + e.getMessage());
            return;
        }
        List<Order> orders = new ArrayList<>();
        List<PairLeg> ordered = new ArrayList<>();
        for (PairLeg leg : open) {
            Integer asset = assetByCoin.get(leg.coin());
            String mid = mids.get(leg.coin());
            if (asset == null || mid == null) {
                errors.add(leg.coin() + ": brak rynku albo ceny na gieldzie");
                continue;
            }
            int szDecimals = szDecimalsByCoin.get(leg.coin());
            boolean buy = !leg.isLong();                       // short zamyka kupno, long — sprzedaż
            BigDecimal limit = new BigDecimal(mid).multiply(buy ? BigDecimal.ONE.add(slippage) : BigDecimal.ONE.subtract(slippage));
            BigDecimal price = HyperliquidWire.price(limit, szDecimals, buy ? RoundingMode.UP : RoundingMode.DOWN);
            orders.add(new Order(asset, buy, price, HyperliquidWire.size(leg.size(), szDecimals), true, Tif.IOC, null));
            ordered.add(leg);
        }
        if (orders.isEmpty()) {
            return;
        }
        List<OrderResult> results;
        try {
            results = exchange.place(orders, vaultAddress);
        } catch (RuntimeException e) {
            errors.add(e.getMessage());
            return;
        }
        for (int i = 0; i < results.size(); i++) {
            PairLeg leg = ordered.get(i);
            switch (results.get(i)) {
                case Filled filled -> {
                    BigDecimal signed = leg.isLong() ? filled.totalSize() : filled.totalSize().negate();
                    closed.add(new ClosedLeg(leg.coin(), filled.totalSize(), filled.averagePrice(),
                            signed.multiply(filled.averagePrice().subtract(leg.entryPrice()))));
                    filledByOid.merge(filled.oid(), filled.totalSize(), BigDecimal::add);
                    log.info("Zamknieto {} {} po {}", leg.coin(), filled.totalSize(), filled.averagePrice());
                }
                case Rejected rejected -> errors.add(leg.coin() + ": " + rejected.error());
                // IOC nie zostaje w księdze — gdyby jednak, następny odczyt pozycji pokaże nogę jako otwartą.
                case HyperliquidExchange.Resting resting -> errors.add(leg.coin() + ": zlecenie zostalo w ksiedze (oid "
                        + resting.oid() + ")");
            }
        }
    }
}
