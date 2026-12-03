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
 * A transfer in or out of a watch-only wallet, from the chain indexer ({@link BscIndexer}): BNB ({@code contract}
 * null) or a BEP-20 token, raw units as the chain has them. Only the tokens the user counts become movements
 * ({@link WalletHistory}); the others stay here and are never income.
 */
@Getter
@Setter
@Entity
public class CryptoWalletTransfer {

  public static final String IN = "IN";
  public static final String OUT = "OUT";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long walletId;
  String ref;
  String hash;
  Long block;
  Instant at;
  String contract;
  String direction;
  BigInteger raw;
  String counterparty;
  /** the gas the wallet paid for the transaction, on one row of the hash only */
  BigInteger feeWei;
  /**
   * the raw balance of the wallet in this asset at the end of the block, read from the chain; set only for the assets
   * whose transfers do not add up to the balance (reflection, fee-on-transfer, rebasing tokens): their units follow
   * these balances, not the transfers
   */
  BigInteger balanceAfter;
}
