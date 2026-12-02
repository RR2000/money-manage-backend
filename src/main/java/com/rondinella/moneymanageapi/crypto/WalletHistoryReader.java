package com.rondinella.moneymanageapi.crypto;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/**
 * The past movements of a wallet, from a chain indexer (an explorer API with a key): what came in and went out of each
 * asset before the wallet's first reading. Not set up yet ({@link #NONE}): a public node only gives today's balances,
 * so the history of a wallet starts at its first reading, and its cost is its value on that day.
 * <p>An implementation is a bean of this type. Its movements are to be stored as crypto movements with the wallet's
 * source ({@link CryptoWallet#source()}, kinds DEPOSIT and WITHDRAWAL, days before the first reading): then the first
 * reading counts only the units those movements do not explain ({@link WalletMovements}).
 */
public interface WalletHistoryReader {

  /** false: no indexer is set up */
  boolean configured();

  /** the movements of {@code wallet} before {@code before}, oldest first */
  List<CryptoMovement> movements(CryptoWallet wallet, LocalDate before) throws IOException;

  WalletHistoryReader NONE = new WalletHistoryReader() {
    @Override
    public boolean configured() {
      return false;
    }

    @Override
    public List<CryptoMovement> movements(CryptoWallet wallet, LocalDate before) {
      return List.of();
    }
  };
}
