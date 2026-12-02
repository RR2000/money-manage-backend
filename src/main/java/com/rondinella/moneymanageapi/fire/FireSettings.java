package com.rondinella.moneymanageapi.fire;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The FIRE settings of the user: one row (id 1). See {@link Fire}. */
@Getter
@Setter
@Entity
public class FireSettings {
  @Id
  Long id;
  LocalDate birthDate;
  BigDecimal expectedExpenses;
  int months = 12;
  BigDecimal withdrawalRate = new BigDecimal("3.50");
  BigDecimal monthlySaving;
  BigDecimal savingIncrease = BigDecimal.ZERO;
  BigDecimal ratePrudent = new BigDecimal("2.00");
  BigDecimal rateBase = new BigDecimal("4.00");
  BigDecimal rateOptimistic = new BigDecimal("5.50");
  boolean includeRealEstate;
  boolean includeOtherAssets;
  boolean includeDebts = true;
  String excludedCategories = "";
  String excludedMovements = "";
  BigDecimal pensionMonthly;
  Integer pensionAge;
}
