package pl.tradeengine.domain.port.pairstop;

import pl.tradeengine.domain.model.pairstop.PairLeg;

import java.util.List;

/** Pozycje perp subkonta, na którym gram parę. */
public interface PairPositionSource {

    /**
     * Wszystkie pozycje subkonta, jak podaje je giełda w tej chwili.
     *
     * @throws RuntimeException gdy odczyt się nie udał — wtedy nie wiadomo nic, a pusta lista
     *                          znaczyłaby „wszystko zamknięte” i zakończyłaby stop
     */
    List<PairLeg> positions();
}
