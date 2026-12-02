package com.rondinella.moneymanageapi.pension;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface PensionFundValueRepository extends JpaRepository<PensionFundValue, Long> {

  List<PensionFundValue> findByFundIdOrderByDayAsc(Long fundId);

  @Modifying
  @Query("DELETE FROM PensionFundValue v WHERE v.fundId = :fundId AND v.source = :source")
  int deleteByFundIdAndSource(Long fundId, PensionFundValue.Source source);

  @Modifying
  @Query("DELETE FROM PensionFundValue v WHERE v.fundId = :fundId")
  int deleteByFundId(Long fundId);
}
