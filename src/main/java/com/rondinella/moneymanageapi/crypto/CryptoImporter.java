package com.rondinella.moneymanageapi.crypto;

import java.util.List;

/**
 * Reads the crypto movements of one exchange or app from its file. One implementation per source (Revolut now; a
 * Binance one when its file is there). The keys of the rows must be stable: the same file read again gives the same
 * keys, so an import adds only what is not there yet.
 */
public interface CryptoImporter {

  /** REVOLUT, BINANCE... */
  String source();

  List<CryptoMovement> read(String text);
}
