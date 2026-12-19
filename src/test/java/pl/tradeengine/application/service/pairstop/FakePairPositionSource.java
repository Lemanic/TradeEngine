package pl.tradeengine.application.service.pairstop;

import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.port.pairstop.PairPositionSource;

import java.util.List;

/** Pozycje subkonta ustawiane w teście; {@link #failing()} udaje niedostępną giełdę. */
public class FakePairPositionSource implements PairPositionSource {

    private List<PairLeg> legs = List.of();
    private boolean failing;

    @Override
    public List<PairLeg> positions() {
        if (failing) {
            throw new IllegalStateException("Hyperliquid nie odpowiada");
        }
        return legs;
    }

    public void set(PairLeg... legs) {
        this.legs = List.of(legs);
        this.failing = false;
    }

    public void failing() {
        this.failing = true;
    }
}
