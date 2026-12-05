package com.rondinella.moneymanageapi.pension;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One operation of a pension fund's statement: what came in by source (own and employer contributions, TFR, other),
 * what went out, the fees taken from it, the amount invested, the unit value and the units. A PENDING one was paid in
 * but not invested yet at the end of its statement's year: the next statement has it again as a contribution.
 */
@Getter
@Setter
@Entity
public class PensionFundMovement {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long fundId;
  int statementYear;
  LocalDate day;
  @Enumerated(EnumType.STRING)
  PensionStatementPdf.Kind kind;
  String label;
  String compartment;
  BigDecimal employee;
  BigDecimal employer;
  BigDecimal tfr;
  BigDecimal other;
  BigDecimal outflow;
  BigDecimal fees;
  BigDecimal invested;
  BigDecimal nav;
  BigDecimal units;
  Instant importedAt;
}
