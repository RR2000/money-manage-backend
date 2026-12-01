package com.rondinella.moneymanageapi.realestate;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** the valuations of the properties */
@Hidden
public interface RealEstateValuationRepository extends JpaRepository<RealEstateValuation, Long> {
  List<RealEstateValuation> findByRealEstateId(Long realEstateId);

  Optional<RealEstateValuation> findByRealEstateIdAndValuedOn(Long realEstateId, LocalDate valuedOn);
}
