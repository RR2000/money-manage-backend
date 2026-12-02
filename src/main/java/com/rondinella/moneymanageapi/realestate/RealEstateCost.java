package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A cost of a change (works, fees), every field optional. Linked to a bank movement: a copy of its amount (as a
 * positive number), day and description, and its id; the movement itself is never changed.
 */
@Getter
@Setter
@Entity
public class RealEstateCost {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long changeId;
  BigDecimal amount;
  String currency;
  LocalDate paidOn;
  String note;
  Long bankTransactionId;
}
