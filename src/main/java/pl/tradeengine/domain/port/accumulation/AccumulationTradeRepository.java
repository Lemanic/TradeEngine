package pl.tradeengine.domain.port.accumulation;

import pl.tradeengine.domain.accumulation.AccumulationTrade;

import java.util.List;

/** History of the accumulation dry run's signals and what the virtual account did with them. */
public interface AccumulationTradeRepository {

    AccumulationTrade save(AccumulationTrade trade);

    /** Every stored signal of {@code symbol}, oldest first. */
    List<AccumulationTrade> findBySymbol(String symbol);
}
