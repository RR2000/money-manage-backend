package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * What an address the wallets traded with is, read once from the chain ({@link CryptoAddresses}): a plain wallet or a
 * contract, and which kind of contract. Name and symbol are the contract's own text, shown as text only.
 */
@Getter
@Setter
@Entity
public class CryptoAddress {

  public enum Kind {
    /** no code: a wallet (a person, an exchange's hot wallet) */
    WALLET,
    /** a token (it has a symbol or decimals) */
    TOKEN,
    /** a liquidity pair (token0 and token1) */
    LP,
    /** a router (factory and WETH) */
    ROUTER,
    /** any other contract: staking, farm, sale, vesting, bridge... */
    CONTRACT
  }

  @Id
  String address;
  boolean contract;
  @Enumerated(EnumType.STRING)
  Kind kind;
  String name;
  String symbol;
  String token0;
  String token1;
  Instant checkedAt;
}
