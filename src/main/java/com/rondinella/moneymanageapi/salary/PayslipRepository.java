package com.rondinella.moneymanageapi.salary;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PayslipRepository extends JpaRepository<Payslip, Long> {
  List<Payslip> findAllByOrderByYearAscMonthAscThirteenthAsc();

  Optional<Payslip> findByEmployerAndYearAndMonthAndThirteenth(String employer, int year, int month,
                                                               boolean thirteenth);
}
