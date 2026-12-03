package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigInteger;
import java.time.Instant;

/**
 * Whether the history of one asset of a wallet adds up to its balance on the chain today ({@link WalletHistory}):
 * RECONCILED, REBUILT (the units follow the balances read at each transfer's block) or UNREADABLE. {@code contract}
 * empty: BNB.
 */
@Getter
@Setter
@Entity
public class CryptoWalletUnits {

  public static final String RECONCILED = "RECONCILED";
  public static final String REBUILT = "REBUILT";
  public static final String UNREADABLE = "UNREADABLE";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long walletId;
  String contract;
  String status;
  BigInteger fromTransfers;
  BigInteger onChain;
  Instant checkedAt;
}
