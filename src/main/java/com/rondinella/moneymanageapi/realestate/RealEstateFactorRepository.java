package com.rondinella.moneymanageapi.realestate;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** the user's own factors of the properties */
@Hidden
public interface RealEstateFactorRepository extends JpaRepository<RealEstateFactor, Long> {
  List<RealEstateFactor> findByRealEstateId(Long realEstateId);
}
