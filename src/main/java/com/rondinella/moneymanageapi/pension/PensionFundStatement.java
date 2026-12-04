package com.rondinella.moneymanageapi.pension;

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
 * The yearly statement of a pension fund as imported: what was paid in since the start and in the year, by source, the
 * net result and the value at the end of the year. Its operations are {@link PensionFundMovement}s, its units at the
 * end of the year {@link PensionFundHolding}s.
 */
@Getter
@Setter
@Entity
public class PensionFundStatement {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long fundId;
  int year;
  LocalDate startDay;
  BigDecimal startValue;
  LocalDate day;
  BigDecimal value;
  BigDecimal employeeTotal;
  BigDecimal employerTotal;
  BigDecimal tfrTotal;
  BigDecimal otherTotal;
  BigDecimal withdrawnTotal;
  BigDecimal resultTotal;
  BigDecimal employeeYear;
  BigDecimal employerYear;
  BigDecimal tfrYear;
  BigDecimal otherYear;
  BigDecimal withdrawnYear;
  BigDecimal resultYear;
  Instant importedAt;
}
