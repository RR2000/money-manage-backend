package com.rondinella.moneymanageapi.savings;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A savings account the bank does not share (e.g. a deposit pocket), rebuilt from the transfers its source account
 * shows: see {@link DerivedAccounts}. {@link #patterns}: one text per line, a transfer's description contains one of
 * them (any case).
 */
@Getter
@Setter
@Entity
public class DerivedAccount {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String name;
  String sourceAccount;
  String patterns;
  BigDecimal annualRate;
  BigDecimal openingBalance;
  LocalDate openingDate;
  String currency;
}
