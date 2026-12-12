package pl.tradeengine.adapter.outbound.persistence.pricealert;

import org.springframework.data.jpa.repository.JpaRepository;
import pl.tradeengine.domain.model.pricealert.PriceAlertStatus;

import java.util.List;

public interface JpaPriceAlertRepository extends JpaRepository<PriceAlertEntity, Long> {

    List<PriceAlertEntity> findByStatusOrderByIdAsc(PriceAlertStatus status);
}
