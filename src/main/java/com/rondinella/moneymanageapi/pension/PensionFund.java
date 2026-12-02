package com.rondinella.moneymanageapi.pension;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A pension fund (fondo pensione): money the user owns but can take only from {@link #accessAge}. Its value over
 * time is in {@link PensionFundValue}; {@link #monthlyContribution} is what goes in from now on (for FIRE).
 */
@Getter
@Setter
@Entity
public class PensionFund {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String name;
  /** who manages it, e.g. the bank; free text */
  String provider;
  String currency;
  /** null: the age of the state pension of the FIRE settings, or 67 */
  Integer accessAge;
  /** what goes in every month from now on; null: nothing */
  BigDecimal monthlyContribution;
  Instant createdAt;
}
