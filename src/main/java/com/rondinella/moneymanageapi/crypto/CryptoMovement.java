package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A movement of crypto at an exchange or app ({@code source}: REVOLUT, later BINANCE...): units of an asset in or out,
 * with their value in euro on that day. A SELL row is one lot sold, with the day and value of its purchase. An
 * IMPLIED_BUY is a purchase the statement only shows through a lot sold later. {@code key}: the same row of the same
 * file always has the same key, so a file imported again adds nothing.
 */
@Getter
@Setter
@Entity
public class CryptoMovement {

  public enum Kind {
    BUY,
    IMPLIED_BUY,
    DEPOSIT,
    WITHDRAWAL,
    SELL,
    STAKING_REWARD,
    LEARN_REWARD,
    /** Binance: Earn interest, airdrops, vouchers (income) */
    EARN_REWARD,
    /** a fee or a tax paid in a coin: its cost is lost */
    FEE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String source;
  @Enumerated(EnumType.STRING)
  Kind kind;
  LocalDate day;
  String asset;
  BigDecimal units;
  /** euro a unit on that day */
  BigDecimal unitPrice;
  /** euro of the units on that day (for SELL: the value sold) */
  BigDecimal value;
  BigDecimal fee;
  /** SELL only: when the lot was bought and what it cost */
  LocalDate purchaseDay;
  BigDecimal purchaseValue;
  /** the time of the trade when the file has it (Binance): the legs of one trade share it; null: only the day */
  java.time.LocalDateTime tradedAt;
  String key;
  /** a wallet movement: the hash of its chain transaction (not stored), to pair a transfer between two wallets */
  @jakarta.persistence.Transient
  String chainTx;
  /** a wallet movement: the address on the other side (not stored) */
  @jakarta.persistence.Transient
  String counterparty;
  /** a wallet movement into or out of a DeFi position: the contract ({@link DefiPositions}, not stored) */
  @jakarta.persistence.Transient
  String position;
}
