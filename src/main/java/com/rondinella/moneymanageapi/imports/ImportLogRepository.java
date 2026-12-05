package com.rondinella.moneymanageapi.imports;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ImportLogRepository extends JpaRepository<ImportLogEntry, Long> {
  List<ImportLogEntry> findAllByOrderByAtDescIdDesc(Pageable page);

  /** the latest import into each account: account, kind, when (ties on the moment: every one of them) */
  @Query("SELECT e.account, e.kind, e.at FROM ImportLogEntry e WHERE e.account IS NOT NULL AND e.at = "
      + "(SELECT max(f.at) FROM ImportLogEntry f WHERE f.account = e.account) ORDER BY e.id DESC")
  List<Object[]> latestByAccount();
}
