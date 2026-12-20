package pl.tradeengine.application.service.pairstop;

import pl.tradeengine.domain.model.pairstop.PairCloseResult;
import pl.tradeengine.domain.model.pairstop.PairLeg;
import pl.tradeengine.domain.port.pairstop.PairCloser;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Zapamiętuje, co kazano zamknąć; odpowiada ustawionym wynikiem albo rzuca, jak giełda, która nie odpowiada. */
public class FakePairCloser implements PairCloser {

    private final List<List<PairLeg>> calls = new ArrayList<>();
    private Function<List<PairLeg>, PairCloseResult> answer =
            legs -> new PairCloseResult(List.of(), List.of(), List.of());
    private RuntimeException failure;

    @Override
    public PairCloseResult close(List<PairLeg> legs) {
        calls.add(List.copyOf(legs));
        if (failure != null) {
            throw failure;
        }
        return answer.apply(legs);
    }

    public void answer(Function<List<PairLeg>, PairCloseResult> answer) {
        this.answer = answer;
    }

    public void failWith(RuntimeException failure) {
        this.failure = failure;
    }

    public List<List<PairLeg>> calls() {
        return List.copyOf(calls);
    }
}
