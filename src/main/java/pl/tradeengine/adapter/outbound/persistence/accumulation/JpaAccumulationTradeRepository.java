package pl.tradeengine.adapter.outbound.persistence.accumulation;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JpaAccumulationTradeRepository extends JpaRepository<AccumulationTradeEntity, Long> {

    List<AccumulationTradeEntity> findBySymbolOrderBySignalTimeAscIdAsc(String symbol);
}
