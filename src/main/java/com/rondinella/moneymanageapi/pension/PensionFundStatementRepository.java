package com.rondinella.moneymanageapi.pension;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PensionFundStatementRepository extends JpaRepository<PensionFundStatement, Long> {

  Optional<PensionFundStatement> findByFundIdAndYear(Long fundId, int year);

  List<PensionFundStatement> findAllByOrderByYearAscFundIdAsc();
}
