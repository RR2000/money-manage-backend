package com.rondinella.moneymanageapi.salary;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TaxCertificateRepository extends JpaRepository<TaxCertificate, Long> {
  List<TaxCertificate> findAllByOrderByYearAsc();

  Optional<TaxCertificate> findByYear(int year);
}
