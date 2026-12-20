package pl.tradeengine.adapter.outbound.persistence.pairstop;

import org.springframework.data.jpa.repository.JpaRepository;
import pl.tradeengine.domain.model.pairstop.PairStopStatus;

import java.util.List;

public interface JpaPairStopRepository extends JpaRepository<PairStopEntity, Long> {

    List<PairStopEntity> findByStatusOrderByIdDesc(PairStopStatus status);
}
