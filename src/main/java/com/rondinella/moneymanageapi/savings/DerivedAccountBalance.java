package com.rondinella.moneymanageapi.savings;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** "The real balance at the end of {@link #day} was {@link #balance}": the rebuilt balance is corrected to it. */
@Getter
@Setter
@Entity
public class DerivedAccountBalance {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long derivedId;
  LocalDate day;
  BigDecimal balance;
}
