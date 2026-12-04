package com.rondinella.moneymanageapi.imports;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImportLogRepository extends JpaRepository<ImportLogEntry, Long> {
  List<ImportLogEntry> findAllByOrderByAtDescIdDesc(Pageable page);
}
