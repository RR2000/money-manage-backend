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

  /** A transfer: between the user's own accounts (a pocket, another bank, himself) or to and from a broker. */
  public enum TransferKind {
    OWN,
    INVESTMENT
  }

  /** Who decided whether a movement is a transfer: the detection, a rule of the user, the user on this movement. */
  public enum TransferSource {
    AUTO,
    RULE,
    MANUAL
  }

  /** Why a movement is a transfer (see TransferDetector). */
  public enum TransferReason {
    DERIVED,
    BROKER,
    SAVINGS,
    PAIR,
    OWN_NAME,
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
  /**
   * a transfer: not spending, not income. For a real movement it is {@code transferKind != null} (Transfers keeps them
   * equal); a MIRROR row of a derived savings account is one too.
   */
  @Column(nullable = false)
  boolean internalTransfer;
  @Enumerated(EnumType.STRING)
  TransferKind transferKind;
  /** null: never decided (not a transfer); MANUAL: the user's choice, which the detection keeps */
  @Enumerated(EnumType.STRING)
  TransferSource transferSource;
  @Enumerated(EnumType.STRING)
  TransferReason transferReason;
  /** the movement of the other account with the same amount, when the transfer was found as a pair */
  Long transferPair;
  @Enumerated(EnumType.STRING)
  DerivedKind derivedKind;
  /** for a MIRROR row: the id of the movement of the source account it comes from */
  Long mirrorOf;
}
