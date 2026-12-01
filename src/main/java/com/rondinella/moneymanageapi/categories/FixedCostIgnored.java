package com.rondinella.moneymanageapi.categories;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** A suggested recurring payment the user chose to ignore ({@link RecurringPayments}): its key and money account. */
@Getter
@Setter
@Entity
public class FixedCostIgnored {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String key;
  String account;
  Instant createdAt;
}
