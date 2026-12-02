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
import java.time.LocalDate;

/**
 * The value of a pension fund on a day, with what was paid in up to then: an estimate (rebuilt from what the user
 * remembers) or a figure of the fund's statement. On the same day a statement wins over an estimate.
 */
@Getter
@Setter
@Entity
public class PensionFundValue {

  public enum Source {
    ESTIMATE,
    STATEMENT
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long fundId;
  LocalDate day;
  /** paid in from the start up to this day; null: not known */
  BigDecimal contributed;
  BigDecimal value;
  @Enumerated(EnumType.STRING)
  Source source;
}
