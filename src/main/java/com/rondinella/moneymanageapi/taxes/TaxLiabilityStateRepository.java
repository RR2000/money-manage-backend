package com.rondinella.moneymanageapi.taxes;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

@Hidden
public interface TaxLiabilityStateRepository extends JpaRepository<TaxLiabilityState, Long> {
  Optional<TaxLiabilityState> findByTaxYearAndCategory(Integer taxYear, String category);
}
