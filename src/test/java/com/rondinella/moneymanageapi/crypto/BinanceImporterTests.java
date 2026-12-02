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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Binance transaction history: made-up rows (the user id column is there and never read). */
public class BinanceImporterTests {

  public static final String LEDGER = String.join("\n",
      "\"User ID\",\"Time\",\"Account\",\"Operation\",\"Coin\",\"Change\",\"Remark\"",
      // euro in from the bank, then 100 EUR -> 1 AAA with a fee in BNB (the BNB came from a deposit)
      "\"1\",\"2025-01-02 10:00:00\",\"Spot\",\"Deposit\",\"EUR\",\"100\",\"\"",
      "\"1\",\"2025-01-02 10:00:00\",\"Spot\",\"Deposit\",\"BNB\",\"1\",\"\"",
      "\"1\",\"2025-01-03 10:00:00\",\"Spot\",\"Buy\",\"AAA\",\"1\",\"\"",
      "\"1\",\"2025-01-03 10:00:00\",\"Spot\",\"Sell\",\"EUR\",\"-100\",\"\"",
      "\"1\",\"2025-01-03 10:00:00\",\"Spot\",\"Fee\",\"BNB\",\"-0.01\",\"\"",
      // moves inside the account: nothing
      "\"1\",\"2025-01-04 10:00:00\",\"Spot\",\"Transfer Between Spot and Funding\",\"AAA\",\"-1\",\"\"",
      "\"1\",\"2025-01-04 10:00:00\",\"Funding\",\"Transfer Between Spot and Funding\",\"AAA\",\"1\",\"\"",
      // Earn: 50 USDC deposited and subscribed, 0.1 interest paid out, 50.2 redeemed (0.2 more: interest too)
      "\"1\",\"2025-02-01 10:00:00\",\"Spot\",\"Deposit\",\"USDC\",\"50\",\"\"",
      "\"1\",\"2025-02-01 11:00:00\",\"Spot\",\"Simple Earn Flexible Subscription\",\"USDC\",\"-50\",\"Binance Earn\"",
      "\"1\",\"2025-02-02 01:00:00\",\"Spot\",\"Simple Earn Flexible Interest\",\"USDC\",\"0.1\",\"Binance Earn\"",
      "\"1\",\"2025-03-01 10:00:00\",\"Spot\",\"Simple Earn Flexible Redemption\",\"USDC\",\"50.2\",\"Binance Earn\"",
      // a margin loan repaid with 0.05 of interest
      "\"1\",\"2025-03-02 10:00:00\",\"Isolated Margin\",\"Isolated Margin Loan\",\"USDC\",\"10\",\"\"",
      "\"1\",\"2025-03-03 10:00:00\",\"Isolated Margin\",\"Isolated Margin Repayment\",\"USDC\",\"-10.05\",\"\"",
      // staking, twice the same row
      "\"1\",\"2025-03-04 01:00:00\",\"Spot\",\"ETH 2.0 Staking Rewards\",\"BETH\",\"0.001\",\"\"",
      "\"1\",\"2025-03-04 01:00:00\",\"Spot\",\"ETH 2.0 Staking Rewards\",\"BETH\",\"0.001\",\"\"",
      // half the AAA sold for 80 EUR, the euro back to the bank, the USDC to another own account
      "\"1\",\"2025-04-01 10:00:00\",\"Spot\",\"Sell\",\"AAA\",\"-0.5\",\"\"",
      "\"1\",\"2025-04-01 10:00:00\",\"Spot\",\"Buy\",\"EUR\",\"80\",\"\"",
      "\"1\",\"2025-04-02 10:00:00\",\"Spot\",\"Fiat Withdraw\",\"EUR\",\"-80\",\"\"",
      "\"1\",\"2025-04-03 10:00:00\",\"Spot\",\"Withdraw\",\"USDC\",\"-50.25\",\"Withdraw fee is included\"");

  private static List<CryptoMovement> read() {
    return new BinanceCryptoImporter().read(LEDGER);
  }

  private static CryptoMovement one(List<CryptoMovement> rows, CryptoMovement.Kind kind, String asset) {
    return rows.stream().filter(m -> m.getKind() == kind && m.getAsset().equals(asset)).findFirst().orElseThrow();
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  @Test
  void theLedgerBecomesMovements() {
    List<CryptoMovement> rows = read();
    assertTrue(rows.stream().allMatch(m -> m.getSource().equals("BINANCE")));
    // the trade: the AAA is worth its euro leg; the fee is a fee
    CryptoMovement aaa = one(rows, CryptoMovement.Kind.BUY, "AAA");
    same("100.00", aaa.getValue());
    same("100", aaa.getUnitPrice());
    same("0.01", one(rows, CryptoMovement.Kind.FEE, "BNB").getUnits());
    // inside the account: nothing; Earn: the interest paid out and the 0.2 redeemed beyond what was subscribed
    assertEquals(0, rows.stream().filter(m -> m.getAsset().equals("AAA") && m.getDay().equals(LocalDate.of(2025, 1, 4))).count());
    List<CryptoMovement> earn = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.EARN_REWARD).toList();
    assertEquals(2, earn.size());
    same("0.3", earn.stream().map(CryptoMovement::getUnits).reduce(BigDecimal.ZERO, BigDecimal::add));
    // the margin: only the interest, as a fee
    same("0.05", rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.FEE && m.getAsset().equals("USDC"))
        .findFirst().orElseThrow().getUnits());
    // the sale gets its value from the euro leg; euro out to the bank is a withdrawal
    same("80.00", one(rows, CryptoMovement.Kind.SELL, "AAA").getValue());
    same("80", rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.WITHDRAWAL && m.getAsset().equals("EUR"))
        .findFirst().orElseThrow().getUnits());
    // a trade leg without euro has no value (the prices of its day give it)
    assertNull(rows.stream().filter(m -> m.getAsset().equals("BETH")).findFirst().orElseThrow().getValue());
    // stable keys, two equal rows two keys
    assertEquals(rows.stream().map(CryptoMovement::getKey).toList(), read().stream().map(CryptoMovement::getKey).toList());
    List<CryptoMovement> staking = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.STAKING_REWARD).toList();
    assertNotEquals(staking.get(0).getKey(), staking.get(1).getKey());
  }

  @Test
  void everythingWentOutAndTheGainsAreThere() {
    List<CryptoMovement> rows = read();
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = Map.of(
        "BNB", new TreeMap<>(Map.of(LocalDate.of(2025, 1, 1), new BigDecimal("500"))),
        "USDC", new TreeMap<>(Map.of(LocalDate.of(2025, 1, 1), new BigDecimal("0.9"))),
        "BETH", new TreeMap<>(Map.of(LocalDate.of(2025, 1, 1), new BigDecimal("2000"))));
    LocalDate end = LocalDate.of(2025, 5, 1);
    List<CryptoPortfolio.Holding> h = CryptoPortfolio.holdings(rows, prices, end);
    // what is left: half the AAA (cost 50), 0.99 BNB, the staked BETH; no euro, no USDC (all sent away)
    assertTrue(h.stream().noneMatch(x -> x.asset().equals("EUR") || x.asset().equals("USDC")), h.toString());
    CryptoPortfolio.Holding aaa = h.stream().filter(x -> x.asset().equals("AAA")).findFirst().orElseThrow();
    same("0.5", aaa.units());
    same("50.00", aaa.cost());
    CryptoPortfolio.Totals t = CryptoPortfolio.totals(rows, prices, h, end);
    // realised: AAA 80 - 50 = 30, the BNB fee (cost 5) and the margin interest (0.045) lost
    same("24.96", t.realised());
    // income: staking 0.002 BETH at 2000 = 4, Earn 0.3 USDC at 0.9 = 0.27
    same("4.27", t.income());
  }

  @Test
  void aWithdrawalToAnotherOwnAccountKeepsItsCost() {
    List<CryptoMovement> rows = new ArrayList<>(read());
    // the USDC arrives at Revolut, 50 units (the fee stayed at Binance), worth 46 that day by the statement
    CryptoMovement arrived = new CryptoMovement();
    arrived.setSource("REVOLUT");
    arrived.setKind(CryptoMovement.Kind.DEPOSIT);
    arrived.setDay(LocalDate.of(2025, 4, 3));
    arrived.setAsset("USDC");
    arrived.setUnits(new BigDecimal("50"));
    arrived.setValue(new BigDecimal("46.00"));
    rows.add(arrived);
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = Map.of(
        "USDC", new TreeMap<>(Map.of(LocalDate.of(2025, 1, 1), new BigDecimal("0.9"))));
    CryptoPortfolio.Holding usdc = CryptoPortfolio.holdings(rows, prices, LocalDate.of(2025, 5, 1)).stream()
        .filter(x -> x.asset().equals("USDC")).findFirst().orElseThrow();
    assertEquals("REVOLUT", usdc.source());
    // the cost of the USDC at Binance (deposited at 0.9: 45, plus the Earn interest at 0.9), not the 46 of the statement
    assertTrue(usdc.cost().compareTo(new BigDecimal("46.00")) < 0, usdc.toString());
  }

  @Test
  void coinsSpentWithBorrowedMoneyKeepTheirCost() {
    // 100 USDC owned at 0.9; 1,000 USDC borrowed on margin and spent on AAA; AAA sold for 1,100 USDC; 1,000.50 repaid
    String ledger = String.join("\n",
        "\"User ID\",\"Time\",\"Account\",\"Operation\",\"Coin\",\"Change\",\"Remark\"",
        "\"1\",\"2026-02-01 10:00:00\",\"Spot\",\"Deposit\",\"USDC\",\"100\",\"\"",
        "\"1\",\"2026-02-11 10:00:00\",\"Isolated Margin\",\"Isolated Margin Loan\",\"USDC\",\"1000\",\"\"",
        "\"1\",\"2026-02-11 10:01:00\",\"Isolated Margin\",\"Transaction Spend\",\"USDC\",\"-1050\",\"\"",
        "\"1\",\"2026-02-11 10:01:00\",\"Isolated Margin\",\"Transaction Buy\",\"AAA\",\"10\",\"\"",
        "\"1\",\"2026-02-22 10:00:00\",\"Isolated Margin\",\"Transaction Sold\",\"AAA\",\"-10\",\"\"",
        "\"1\",\"2026-02-22 10:00:00\",\"Isolated Margin\",\"Transaction Revenue\",\"USDC\",\"1100\",\"\"",
        "\"1\",\"2026-02-22 10:01:00\",\"Isolated Margin\",\"Isolated Margin Repayment\",\"USDC\",\"-1000.50\",\"\"");
    List<CryptoMovement> rows = new BinanceCryptoImporter().read(ledger);
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = Map.of(
        "USDC", new TreeMap<>(Map.of(LocalDate.of(2026, 1, 1), new BigDecimal("0.9"))));
    CryptoPortfolio.Holding usdc = CryptoPortfolio.holdings(rows, prices, LocalDate.of(2026, 3, 1)).stream()
        .filter(h -> h.asset().equals("USDC")).findFirst().orElseThrow();
    // 100 + 1000 - 1050 + 1100 - 1000 - 0.50 = 149.50 USDC; never below zero, so the cost stays about 0.9 a unit
    same("149.5", usdc.units());
    assertTrue(usdc.cost().compareTo(new BigDecimal("150")) < 0 && usdc.cost().compareTo(new BigDecimal("120")) > 0,
        usdc.toString());
  }
}
