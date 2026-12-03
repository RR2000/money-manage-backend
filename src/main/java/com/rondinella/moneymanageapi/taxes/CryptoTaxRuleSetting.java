package com.rondinella.moneymanageapi.taxes;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** The user's crypto tax rule (table crypto_tax_rule, one row, id 1). See {@link com.rondinella.moneymanageapi.crypto.CryptoFiscal.Rule}. */
@Getter
@Setter
@Entity
@Table(name = "crypto_tax_rule")
public class CryptoTaxRuleSetting {
  public static final short ID = 1;

  @Id
  Short id;
  boolean cryptoToEmt;
  boolean cryptoToOtherStable;
  Instant updatedAt;
}
