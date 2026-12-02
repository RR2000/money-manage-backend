package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The daily readings of a wallet as movements, and what they make: holdings, value and cost. Made-up numbers. */
class WalletMovementsTests {

  private static final LocalDate D1 = LocalDate.of(2026, 12, 1);
  private static final LocalDate D2 = D1.plusDays(1);
  private static final LocalDate D3 = D1.plusDays(2);

  static CryptoWallet wallet(long id, String label) {
    CryptoWallet w = new CryptoWallet();
    w.setId(id);
    w.setChain("BSC");
    w.setAddress("0x" + "0".repeat(39) + id);
    w.setLabel(label);
    return w;
  }

  static CryptoWalletBalance reading(long wallet, LocalDate day, String asset, String units) {
    CryptoWalletBalance b = new CryptoWalletBalance();
    b.setWalletId(wallet);
    b.setDay(day);
    b.setAsset(asset);
    b.setUnits(new BigDecimal(units));
    return b;
  }

  static CryptoMovement movement(String source, CryptoMovement.Kind kind, LocalDate day, String asset, String units,
                                 String value) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(source);
    m.setKind(kind);
    m.setDay(day);
    m.setAsset(asset);
    m.setUnits(new BigDecimal(units));
    m.setValue(value == null ? null : new BigDecimal(value));
    return m;
  }

  static Map<String, NavigableMap<LocalDate, BigDecimal>> prices() {
    NavigableMap<LocalDate, BigDecimal> bnb = new TreeMap<>(Map.of(D1, new BigDecimal("500"), D2,
        new BigDecimal("600"), D3, new BigDecimal("550")));
    NavigableMap<LocalDate, BigDecimal> usdt = new TreeMap<>(Map.of(D1, new BigDecimal("0.9")));
    return Map.of("BNB", bnb, "USDT", usdt);
  }

  @Test
  void theReadingsAsMovements() {
    CryptoWallet w = wallet(1, "Cold");
    List<CryptoMovement> m = WalletMovements.of(w, List.of(
        reading(1, D1, "BNB", "2"), reading(1, D1, "USDT", "100"), reading(1, D1, "CAKE", "0"),
        reading(1, D2, "BNB", "3"), reading(1, D2, "USDT", "100"), reading(1, D2, "CAKE", "0"),
        reading(1, D3, "BNB", "2.5"), reading(1, D3, "CAKE", "0")), List.of());
    // D1: what is there; D2: one BNB more; D3: half a BNB less, USDT not read that day: unchanged
    assertEquals(4, m.size(), m.toString());
    assertEquals("BSC Cold", m.getFirst().getSource());
    assertEquals(List.of("DEPOSIT 2026-12-01 BNB 2", "DEPOSIT 2026-12-01 USDT 100", "DEPOSIT 2026-12-02 BNB 1",
            "WITHDRAWAL 2026-12-03 BNB 0.5"),
        m.stream().map(x -> x.getKind() + " " + x.getDay() + " " + x.getAsset() + " "
            + x.getUnits().stripTrailingZeros().toPlainString()).toList());
    assertTrue(m.stream().allMatch(x -> x.getValue() == null && x.getKey().startsWith("WALLET:1:")));
  }

  @Test
  void holdingsAndValueFromTheFirstReadingOn() {
    List<CryptoMovement> m = WalletMovements.of(wallet(1, "Cold"), List.of(
        reading(1, D1, "BNB", "2"), reading(1, D1, "USDT", "100"),
        reading(1, D2, "BNB", "3"), reading(1, D2, "USDT", "100")), List.of());
    // nothing before the first reading
    assertEquals(0, BigDecimal.ZERO.compareTo(CryptoPortfolio.valueOn(m, prices(), D1.minusDays(1))));
    // D1: 2 x 500 + 100 x 0.9
    assertEquals(0, new BigDecimal("1090.00").compareTo(CryptoPortfolio.valueOn(m, prices(), D1)));
    // D2: 3 x 600 + 90
    assertEquals(0, new BigDecimal("1890.00").compareTo(CryptoPortfolio.valueOn(m, prices(), D2)));
    List<CryptoPortfolio.Holding> h = CryptoPortfolio.holdings(m, prices(), D2);
    CryptoPortfolio.Holding bnb = h.stream().filter(x -> x.asset().equals("BNB")).findFirst().orElseThrow();
    assertEquals("BSC Cold", bnb.source());
    // the cost: the value of the first reading (2 x 500), plus the BNB that came in later at its price (600)
    assertEquals(0, new BigDecimal("1600").compareTo(bnb.cost()));
    assertEquals(0, new BigDecimal("200").compareTo(bnb.unrealised()));
  }

  @Test
  void aTransferFromAnExchangeKeepsItsCost() {
    List<CryptoMovement> all = new ArrayList<>(List.of(
        movement("BINANCE", CryptoMovement.Kind.BUY, D1.minusDays(30), "BNB", "1", "300"),
        movement("BINANCE", CryptoMovement.Kind.WITHDRAWAL, D2, "BNB", "1", null)));
    all.addAll(WalletMovements.of(wallet(1, "Cold"), List.of(
        reading(1, D1, "BNB", "2"), reading(1, D3, "BNB", "3")), all));
    CryptoPortfolio.Holding bnb = CryptoPortfolio.holdings(all, prices(), D3).getFirst();
    assertEquals("BSC Cold", bnb.source());
    assertEquals(0, new BigDecimal("3").compareTo(bnb.units()));
    // 2 x 500 at the first reading, and the 300 the BNB bought at Binance cost
    assertEquals(0, new BigDecimal("1300").compareTo(bnb.cost()));
  }

  @Test
  void aKnownHistoryLeavesToTheFirstReadingOnlyWhatItDoesNotExplain() {
    List<CryptoMovement> stored = List.of(
        movement("BSC Cold", CryptoMovement.Kind.DEPOSIT, D1.minusDays(10), "BNB", "1.5", "600"));
    List<CryptoMovement> m = WalletMovements.of(wallet(1, "Cold"), List.of(reading(1, D1, "BNB", "2")), stored);
    assertEquals(1, m.size());
    assertEquals(0, new BigDecimal("0.5").compareTo(m.getFirst().getUnits()));
    List<CryptoMovement> all = new ArrayList<>(stored);
    all.addAll(m);
    // 600 of the history, 0.5 x 500 at the first reading
    assertEquals(0, new BigDecimal("850").compareTo(CryptoPortfolio.holdings(all, prices(), D1).getFirst().cost()));
  }

  @Test
  void aWalletNeverReadHasNothing() {
    assertTrue(WalletMovements.of(wallet(1, "Cold"), List.of(), List.of()).isEmpty());
  }
}
