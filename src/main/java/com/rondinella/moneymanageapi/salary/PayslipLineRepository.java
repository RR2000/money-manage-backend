package com.rondinella.moneymanageapi.salary;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface PayslipLineRepository extends JpaRepository<PayslipLine, Long> {
  List<PayslipLine> findByPayslipIdInOrderByPayslipIdAscPositionAsc(Collection<Long> payslipIds);

  @Modifying
  @Query("DELETE FROM PayslipLine l WHERE l.payslipId = :payslipId")
  int deleteByPayslipId(Long payslipId);
}
