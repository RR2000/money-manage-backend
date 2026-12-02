package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * The daily readings of a wallet as crypto movements, so that its holdings, value and cost follow the same rules as
 * the exchanges ({@link CryptoPortfolio}), without the database. Built on the fly, never stored.
 * <ul>
 *   <li>The first reading: a DEPOSIT of every asset with units (less what the stored movements of the same source
 *   before that day already explain), without a value: its cost is its value on that day.</li>
 *   <li>Every next reading: the change of each asset since the reading before, a DEPOSIT when it grew, a WITHDRAWAL
 *   when it shrank. A deposit at a wallet and a withdrawal at an exchange (or the other way round) of about the same
 *   units within a few days are a transfer between the user's own accounts and keep their cost.</li>
 *   <li>An asset missing from a reading has not changed. Before the first reading the wallet holds nothing (unless
 *   its history is known).</li>
 * </ul>
 */
public final class WalletMovements {

  private WalletMovements() {
  }

  /**
   * @param readings the balances of the wallet, every day it was read
   * @param stored   the stored movements of any source (only the ones of this wallet's source before its first reading
   *                 count: its history, when an indexer gave it)
   */
  static List<CryptoMovement> of(CryptoWallet wallet, List<CryptoWalletBalance> readings, List<CryptoMovement> stored) {
    List<CryptoMovement> out = new ArrayList<>();
    if (readings.isEmpty()) {
      return out;
    }
    String source = wallet.source();
    NavigableMap<LocalDate, Map<String, BigDecimal>> days = new TreeMap<>();
    for (CryptoWalletBalance b : readings) {
      days.computeIfAbsent(b.getDay(), d -> new TreeMap<>()).merge(b.getAsset(), b.getUnits(), BigDecimal::add);
    }
    LocalDate first = days.firstKey();
    Map<String, BigDecimal> held = new HashMap<>();
    for (CryptoMovement m : stored) {
      if (source.equals(m.getSource()) && m.getDay().isBefore(first)) {
        BigDecimal u = CryptoPortfolio.in(m.getKind()) ? m.getUnits() : m.getUnits().negate();
        held.merge(m.getAsset(), u, BigDecimal::add);
      }
    }
    days.forEach((day, assets) -> assets.forEach((asset, units) -> {
      BigDecimal change = units.subtract(held.getOrDefault(asset, BigDecimal.ZERO));
      held.put(asset, units);
      if (change.signum() != 0) {
        out.add(movement(wallet, source, day, asset, change));
      }
    }));
    return out;
  }

  private static CryptoMovement movement(CryptoWallet wallet, String source, LocalDate day, String asset,
                                         BigDecimal change) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(source);
    m.setKind(change.signum() > 0 ? CryptoMovement.Kind.DEPOSIT : CryptoMovement.Kind.WITHDRAWAL);
    m.setDay(day);
    m.setAsset(asset);
    m.setUnits(change.abs());
    m.setKey("WALLET:" + wallet.getId() + ":" + day + ":" + asset);
    return m;
  }
}
