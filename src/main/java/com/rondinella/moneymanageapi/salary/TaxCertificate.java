package com.rondinella.moneymanageapi.salary;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/** A yearly tax certificate (Certificazione Unica) as imported from its PDF (see {@link TaxCertificatePdf}). */
@Getter
@Setter
@Entity
public class TaxCertificate {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  int year;
  BigDecimal income;
  BigDecimal incomeTax;
  BigDecimal regionalTax;
  BigDecimal municipalAdvance;
  BigDecimal municipalBalance;
  BigDecimal municipalNextAdvance;
  BigDecimal socialTaxable;
  BigDecimal socialEmployee;
  Instant importedAt;
}
