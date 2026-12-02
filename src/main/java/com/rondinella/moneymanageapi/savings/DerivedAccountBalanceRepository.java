package com.rondinella.moneymanageapi.savings;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Hidden
public interface DerivedAccountBalanceRepository extends JpaRepository<DerivedAccountBalance, Long> {
  List<DerivedAccountBalance> findByDerivedIdOrderByDayAsc(Long derivedId);

  Optional<DerivedAccountBalance> findByDerivedIdAndDay(Long derivedId, LocalDate day);
}
