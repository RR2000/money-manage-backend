package com.rondinella.moneymanageapi.imports;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ImportLogRepository extends JpaRepository<ImportLogEntry, Long> {
  List<ImportLogEntry> findAllByOrderByAtDescIdDesc(Pageable page);

  /** account and kind of every import that wrote one account, newest first */
  @Query("SELECT e.account, e.kind FROM ImportLogEntry e WHERE e.account IS NOT NULL ORDER BY e.at DESC, e.id DESC")
  List<Object[]> accountKindsNewestFirst();
}
