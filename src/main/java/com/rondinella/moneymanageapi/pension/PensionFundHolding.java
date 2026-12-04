package com.rondinella.moneymanageapi.pension;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** The units of one compartment at the end of the year of a {@link PensionFundStatement}. */
@Getter
@Setter
@Entity
public class PensionFundHolding {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long statementId;
  String compartment;
  BigDecimal units;
  BigDecimal nav;
  BigDecimal value;
}
