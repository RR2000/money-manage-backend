package com.rondinella.moneymanageapi.realestate;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** the costs of the changes */
@Hidden
public interface RealEstateCostRepository extends JpaRepository<RealEstateCost, Long> {
  List<RealEstateCost> findByChangeIdIn(Collection<Long> changeIds);

  long countByChangeId(Long changeId);

  Optional<RealEstateCost> findByIdAndChangeId(Long id, Long changeId);

  boolean existsByChangeIdAndBankTransactionId(Long changeId, Long bankTransactionId);
}
