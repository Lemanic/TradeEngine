package pl.tradeengine.adapter.outbound.persistence.pairstop;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JpaPairStopChangeRepository extends JpaRepository<PairStopChangeEntity, Long> {

    List<PairStopChangeEntity> findByPairStopIdOrderByIdAsc(Long pairStopId);
}
