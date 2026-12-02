package com.rondinella.moneymanageapi.planned;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A cost that comes back every few years (table planned_expense, see {@link PlannedExpenses}). */
@Getter
@Setter
@Entity
@NoArgsConstructor
public class PlannedExpense {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  private String name;
  /** euro at the prices of {@link #referenceMonth} */
  private BigDecimal amount;
  /** first day of the month */
  private LocalDate referenceMonth;
  private Integer everyYears;
  /** first day of the month, as written */
  private LocalDate nextDue;
}
