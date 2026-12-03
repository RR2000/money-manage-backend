package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * A watch-only wallet of the user on a public chain ({@code chain}: BSC): only its public address. Its balances are
 * read by the server ({@link CryptoWallets}) and kept by day in {@link CryptoWalletBalance}; its holdings are the
 * source {@link #source()}.
 */
@Getter
@Setter
@Entity
public class CryptoWallet {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String chain;
  /** lowercase 0x + 40 hex */
  String address;
  String label;
  Instant createdAt;
  /** the last reading that worked */
  Instant lastRefreshAt;
  /** what went wrong at the last reading (UNREACHABLE, RPC_ERROR, BAD_DATA); null: nothing */
  String lastError;
  /** the history ({@link WalletHistory}): the first block not read yet, when it was read, what stopped it */
  Long historyNextBlock = 0L;
  Instant historyScannedAt;
  String historyError;

  /** the source of its holdings, e.g. "BSC Ledger" */
  public String source() {
    return chain + " " + label;
  }
}
