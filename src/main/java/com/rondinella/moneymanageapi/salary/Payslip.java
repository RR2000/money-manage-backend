package com.rondinella.moneymanageapi.salary;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A payslip as imported from its PDF (see {@link PayslipPdf}): the month, the totals as printed, what was withheld
 * (income tax with the year-end adjustment, social contributions, regional and municipal taxes) and the TFR paid to a
 * pension fund or to the INPS treasury fund. Its lines are {@link PayslipLine}.
 */
@Getter
@Setter
@Entity
public class Payslip {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String employer;
  int year;
  int month;
  boolean thirteenth;
  LocalDate payDay;
  BigDecimal gross;
  BigDecimal deductions;
  BigDecimal net;
  BigDecimal taxable;
  BigDecimal incomeTax;
  BigDecimal social;
  BigDecimal regionalTax;
  BigDecimal municipalTax;
  BigDecimal tfrToFund;
  BigDecimal tfrToTreasury;
  Instant importedAt;
}
