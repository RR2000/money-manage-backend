package com.rondinella.moneymanageapi.realestate;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** the changes of the properties */
@Hidden
public interface RealEstateChangeRepository extends JpaRepository<RealEstateChange, Long> {
  List<RealEstateChange> findByRealEstateId(Long realEstateId);

  Optional<RealEstateChange> findByIdAndRealEstateId(Long id, Long realEstateId);

  boolean existsByRealEstateIdAndEffectiveOnAndIdNot(Long realEstateId, LocalDate effectiveOn, Long id);
}
