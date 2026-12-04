package com.rondinella.moneymanageapi.salary;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** A line of a {@link Payslip}, as printed (see {@link PayslipPdf.Line}). */
@Getter
@Setter
@Entity
public class PayslipLine {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long payslipId;
  int position;
  @Enumerated(EnumType.STRING)
  PayslipPdf.Section section;
  String code;
  String description;
  @Enumerated(EnumType.STRING)
  PayslipPdf.Category category;
  BigDecimal quantity;
  BigDecimal base;
  BigDecimal rate;
  BigDecimal figurative;
  BigDecimal deduction;
  BigDecimal earning;
}
