package com.rondinella.moneymanageapi.taxes;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

/**
 * A tax liability set by hand (table tax_liability_state): paid on {@code paidOn}, or kept open when it is null. See
 * {@link TaxRules}.
 */
@Getter
@Setter
@Entity
public class TaxLiabilityState {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Integer taxYear;
  String category;
  LocalDate paidOn;
}
