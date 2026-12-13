package pl.tradeengine.adapter.outbound.persistence.accumulation;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import pl.tradeengine.domain.accumulation.AccumulationTrade;
import pl.tradeengine.domain.port.accumulation.AccumulationTradeRepository;

import java.time.ZoneOffset;
import java.util.List;

@Repository
public class AccumulationTradePersistenceAdapter implements AccumulationTradeRepository {

    private final JpaAccumulationTradeRepository jpaRepository;

    public AccumulationTradePersistenceAdapter(JpaAccumulationTradeRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public AccumulationTrade save(AccumulationTrade t) {
        AccumulationTradeEntity e = new AccumulationTradeEntity();
        e.setSymbol(t.symbol());
        e.setVariant(t.variant());
        e.setSide(t.side());
        e.setSignalTime(t.signalTime().atOffset(ZoneOffset.UTC));
        e.setCycle(t.cycle());
        e.setNumberInCycle(t.number());
        e.setPrice(t.price());
        e.setExecuted(t.executed());
        e.setSkipReason(t.skipReason());
        e.setBtc(t.btc());
        e.setUsd(t.usd());
        e.setContextWt1(t.contextWt1());
        e.setWindowWt1(t.windowWt1());
        e.setEntryWt1(t.entryWt1());
        e.setEquityAfter(t.equityAfter());
        e.setCashAfter(t.cashAfter());
        e.setBtcAfter(t.btcAfter());
        e.setCoreBtcAfter(t.coreBtcAfter());
        e.setExposureAfter(t.exposureAfter());
        e.setRecordedAt(t.recordedAt().atOffset(ZoneOffset.UTC));
        return t.withId(jpaRepository.save(e).getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<AccumulationTrade> findBySymbol(String symbol) {
        return jpaRepository.findBySymbolOrderBySignalTimeAscIdAsc(symbol).stream()
                .map(AccumulationTradePersistenceAdapter::toDomain)
                .toList();
    }

    private static AccumulationTrade toDomain(AccumulationTradeEntity e) {
        return new AccumulationTrade(e.getId(), e.getSymbol(), e.getVariant(), e.getSide(), e.getSignalTime().toInstant(), e.getCycle(),
                e.getNumberInCycle(), e.getPrice(), e.isExecuted(), e.getSkipReason(), e.getBtc(), e.getUsd(),
                e.getContextWt1(), e.getWindowWt1(), e.getEntryWt1(), e.getEquityAfter(), e.getCashAfter(),
                e.getBtcAfter(), e.getCoreBtcAfter(), e.getExposureAfter(), e.getRecordedAt().toInstant());
    }
}
