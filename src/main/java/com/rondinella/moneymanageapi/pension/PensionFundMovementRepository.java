package com.rondinella.moneymanageapi.pension;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PensionFundMovementRepository extends JpaRepository<PensionFundMovement, Long> {

  List<PensionFundMovement> findByFundIdOrderByDayAscIdAsc(Long fundId);

  List<PensionFundMovement> findAllByOrderByDayAscIdAsc();
}
