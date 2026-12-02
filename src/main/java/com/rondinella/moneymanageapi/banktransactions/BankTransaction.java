package com.rondinella.moneymanageapi.banktransactions;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.sql.Timestamp;

/**
 * One movement of a bank account. Every movement has an id of its own: two movements of the same day with the same
 * description are two rows. {@link #externalRef} is the bank's id of the movement (open banking), unique per account.
 * {@link #categoryId} is its category (null: none), {@link #categorySource} who gave it: a rule (another rule may change
 * it) or the user (no rule touches it).
 */
@Getter
@Setter
@Entity
public class BankTransaction {

  /** Where a movement comes from. */
  public enum Source {
    FILE,
    MANUAL,
    BANK,
    /** written by DerivedAccounts for a derived savings account (see {@link DerivedKind}) */
    DERIVED
  }

  /** What a DERIVED row is: the mirror of a transfer, estimated interest, a correction to a real balance, the opening. */
  public enum DerivedKind {
    MIRROR,
    INTEREST,
    CORRECTION,
    OPENING
  }

  /** Who gave a movement its category. */
  public enum CategorySource {
    RULE,
    MANUAL
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String account;
  Timestamp datetime;
  String description;
  BigDecimal amount;
  BigDecimal fee;
  String currency;
  BigDecimal cumulativeAmount;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  Source source = Source.FILE;
  String externalRef;
  Long categoryId;
  @Enumerated(EnumType.STRING)
  CategorySource categorySource;
  /** a move between two accounts of the same person: not spending, not income (derived savings accounts) */
  @Column(nullable = false)
  boolean internalTransfer;
  @Enumerated(EnumType.STRING)
  DerivedKind derivedKind;
  /** for a MIRROR row: the id of the movement of the source account it comes from */
  Long mirrorOf;
}
