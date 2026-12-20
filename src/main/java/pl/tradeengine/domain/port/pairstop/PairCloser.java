package pl.tradeengine.domain.port.pairstop;

import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;

import java.util.List;

/**
 * Zamyka nogi pary zleceniami giełdy (etap 1). Nie rzuca przy odmowie giełdy — odmowa to część wyniku, bo po niej
 * trzeba powiedzieć, co zostało otwarte. Rzucić może tylko przy błędzie, po którym nie wiadomo nic.
 */
public interface PairCloser {

    PairCloseResult close(List<PairLeg> legs);
}
