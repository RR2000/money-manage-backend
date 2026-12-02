package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The units of an asset in a wallet on a day, as the chain said at the reading of that day (zero included). */
@Getter
@Setter
@Entity
public class CryptoWalletBalance {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long walletId;
  LocalDate day;
  String asset;
  BigDecimal units;
}
