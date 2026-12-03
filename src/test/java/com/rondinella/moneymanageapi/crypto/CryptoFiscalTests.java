package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The crypto as the tax return sees it, from a made-up Binance history and made-up prices. */
public class CryptoFiscalTests {

  static final LocalDate JAN = LocalDate.of(2026, 1, 10);
  static final LocalDate MAR = LocalDate.of(2026, 3, 1);
  static final CryptoFiscal.Rule ONLY_TO_EURO = new CryptoFiscal.Rule(false, false);

  /**
   * 1000 EUR into 0.025 BTC (cost 1000); on 1 March, BTC at 50000, 0.005 BTC (250, cost 200) each into USDT, USDC, ETH and
   * EUR; then the USDT and the ETH sold for 250 EUR each.
   */
  public static final String HISTORY = String.join("\n",
      "\"User ID\",\"Time\",\"Account\",\"Operation\",\"Coin\",\"Change\",\"Remark\"",
      "\"1\",\"2026-01-10 10:00:00\",\"Spot\",\"Deposit\",\"EUR\",\"1000\",\"\"",
      "\"1\",\"2026-01-10 10:05:00\",\"Spot\",\"Transaction Buy\",\"BTC\",\"0.025\",\"\"",
      "\"1\",\"2026-01-10 10:05:00\",\"Spot\",\"Transaction Spend\",\"EUR\",\"-1000\",\"\"",
      "\"1\",\"2026-03-01 09:00:00\",\"Spot\",\"Transaction Sold\",\"BTC\",\"-0.005\",\"\"",
      "\"1\",\"2026-03-01 09:00:00\",\"Spot\",\"Transaction Revenue\",\"USDT\",\"277.7777777\",\"\"",
      "\"1\",\"2026-03-01 09:10:00\",\"Spot\",\"Transaction Sold\",\"BTC\",\"-0.005\",\"\"",
      "\"1\",\"2026-03-01 09:10:00\",\"Spot\",\"Transaction Revenue\",\"USDC\",\"277.7777777\",\"\"",
      "\"1\",\"2026-03-01 09:20:00\",\"Spot\",\"Binance Convert\",\"BTC\",\"-0.005\",\"\"",
      "\"1\",\"2026-03-01 09:20:00\",\"Spot\",\"Binance Convert\",\"ETH\",\"0.125\",\"\"",
      "\"1\",\"2026-03-01 09:30:00\",\"Spot\",\"Transaction Sold\",\"BTC\",\"-0.005\",\"\"",
      "\"1\",\"2026-03-01 09:30:00\",\"Spot\",\"Transaction Revenue\",\"EUR\",\"250\",\"\"",
      "\"1\",\"2026-03-01 09:30:00\",\"Spot\",\"Transaction Fee\",\"EUR\",\"-0.25\",\"\"",
      "\"1\",\"2026-03-01 09:40:00\",\"Spot\",\"Transaction Sold\",\"USDT\",\"-277.7777777\",\"\"",
      "\"1\",\"2026-03-01 09:40:00\",\"Spot\",\"Transaction Revenue\",\"EUR\",\"250\",\"\"",
      "\"1\",\"2026-03-01 09:50:00\",\"Spot\",\"Transaction Sold\",\"ETH\",\"-0.125\",\"\"",
      "\"1\",\"2026-03-01 09:50:00\",\"Spot\",\"Transaction Revenue\",\"EUR\",\"250\",\"\"") + "\n";

  static Map<String, NavigableMap<LocalDate, BigDecimal>> prices() {
    Map<String, NavigableMap<LocalDate, BigDecimal>> p = new TreeMap<>();
    p.put("BTC", new TreeMap<>(Map.of(JAN, new BigDecimal("40000"), MAR, new BigDecimal("50000"))));
    p.put("ETH", new TreeMap<>(Map.of(MAR, new BigDecimal("2000"))));
    p.put("USDT", new TreeMap<>(Map.of(MAR, new BigDecimal("0.9"))));
    p.put("USDC", new TreeMap<>(Map.of(MAR, new BigDecimal("0.9"))));
    return p;
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  private static BigDecimal sum(List<CryptoFiscal.Disposal> ds, CryptoFiscal.Operation op) {
    return ds.stream().filter(d -> d.operation() == op).map(d -> d.value().subtract(d.cost()))
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static BigDecimal taxable(List<CryptoFiscal.Disposal> ds) {
    return ds.stream().filter(CryptoFiscal.Disposal::taxable).map(CryptoFiscal.Disposal::gain)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static CryptoFiscal.Disposal one(List<CryptoFiscal.Disposal> ds, CryptoFiscal.Operation op) {
    List<CryptoFiscal.Disposal> found = ds.stream().filter(d -> d.operation() == op).toList();
    assertEquals(1, found.size(), op + " " + ds);
    return found.get(0);
  }

  @Test
  void theClassesAndTheOperations() {
    assertEquals(CryptoFiscal.AssetClass.FIAT, CryptoFiscal.classOf("EUR"));
    assertEquals(CryptoFiscal.AssetClass.EMT_STABLECOIN, CryptoFiscal.classOf("USDC"));
    assertEquals(CryptoFiscal.AssetClass.EMT_STABLECOIN, CryptoFiscal.classOf("EURC"));
    assertEquals(CryptoFiscal.AssetClass.OTHER_STABLECOIN, CryptoFiscal.classOf("USDT"));
    assertEquals(CryptoFiscal.AssetClass.OTHER_STABLECOIN, CryptoFiscal.classOf("BUSD"));
    assertEquals(CryptoFiscal.AssetClass.CRYPTO, CryptoFiscal.classOf("BTC"));
    CryptoFiscal.Rule agenzia = CryptoFiscal.Rule.AGENZIA;
    CryptoFiscal.AssetClass crypto = CryptoFiscal.AssetClass.CRYPTO;
    for (CryptoFiscal.Rule r : List.of(agenzia, ONLY_TO_EURO)) {
      // the sure cases do not depend on the rule
      assertTrue(r.taxable(CryptoFiscal.Operation.CRYPTO_TO_EUR, crypto));
      assertTrue(r.taxable(CryptoFiscal.Operation.STABLE_TO_EUR, CryptoFiscal.AssetClass.OTHER_STABLECOIN));
      assertFalse(r.taxable(CryptoFiscal.Operation.CRYPTO_TO_CRYPTO, crypto));
      assertFalse(r.taxable(CryptoFiscal.Operation.STABLE_TO_STABLE, CryptoFiscal.AssetClass.EMT_STABLECOIN));
    }
    assertTrue(agenzia.taxable(CryptoFiscal.Operation.CRYPTO_TO_EMT, crypto));
    assertTrue(agenzia.taxable(CryptoFiscal.Operation.CRYPTO_TO_OTHER_STABLE, crypto));
    assertFalse(ONLY_TO_EURO.taxable(CryptoFiscal.Operation.CRYPTO_TO_EMT, crypto));
    // stablecoin to crypto follows the switch of the stablecoin given
    CryptoFiscal.Rule onlyEmt = new CryptoFiscal.Rule(true, false);
    assertTrue(onlyEmt.taxable(CryptoFiscal.Operation.STABLE_TO_CRYPTO, CryptoFiscal.AssetClass.EMT_STABLECOIN));
    assertFalse(onlyEmt.taxable(CryptoFiscal.Operation.STABLE_TO_CRYPTO, CryptoFiscal.AssetClass.OTHER_STABLECOIN));
    assertEquals(CryptoFiscal.Operation.STABLE_TO_CRYPTO,
        CryptoFiscal.operation(CryptoFiscal.AssetClass.OTHER_STABLECOIN, crypto));
  }

  @Test
  void theAgenziaReadingTaxesEveryExchangeButBetweenCrypto() {
    List<CryptoMovement> rows = new BinanceCryptoImporter().read(HISTORY);
    assertTrue(rows.stream().allMatch(m -> m.getTradedAt() != null));
    CryptoFiscal.Result r = CryptoFiscal.walk(rows, prices(), CryptoFiscal.Rule.AGENZIA, MAR);
    List<CryptoFiscal.Disposal> ds = r.disposals();
    // each 0.005 BTC: worth 250, cost 200
    CryptoFiscal.Disposal toUsdt = one(ds, CryptoFiscal.Operation.CRYPTO_TO_OTHER_STABLE);
    assertTrue(toUsdt.taxable());
    same("250", toUsdt.value());
    same("200", toUsdt.cost());
    same("50", toUsdt.gain());
    assertTrue(one(ds, CryptoFiscal.Operation.CRYPTO_TO_EMT).taxable());
    CryptoFiscal.Disposal toEth = one(ds, CryptoFiscal.Operation.CRYPTO_TO_CRYPTO);
    assertFalse(toEth.taxable());
    same("0", toEth.gain());
    // the USDT cost what it was worth (250): sold for 250, nothing; the ETH took over the BTC's cost (200): +50
    same("0", one(ds, CryptoFiscal.Operation.STABLE_TO_EUR).gain());
    same("100", sum(ds, CryptoFiscal.Operation.CRYPTO_TO_EUR));
    same("200", taxable(ds));
    // left: 0.005 BTC (cost 200) and the USDC (cost 250, worth 250)
    same("200", r.cost().get("BINANCE|BTC").setScale(2, java.math.RoundingMode.HALF_UP));
    same("250", r.cost().get("BINANCE|USDC").setScale(2, java.math.RoundingMode.HALF_UP));
    same("50", r.latentGain(rows, prices(), MAR));
  }

  @Test
  void onlyToEuroCarriesTheCostIntoTheStablecoins() {
    List<CryptoMovement> rows = new BinanceCryptoImporter().read(HISTORY);
    CryptoFiscal.Result r = CryptoFiscal.walk(rows, prices(), ONLY_TO_EURO, MAR);
    List<CryptoFiscal.Disposal> ds = r.disposals();
    assertFalse(one(ds, CryptoFiscal.Operation.CRYPTO_TO_OTHER_STABLE).taxable());
    assertFalse(one(ds, CryptoFiscal.Operation.CRYPTO_TO_EMT).taxable());
    // the USDT kept the BTC's cost (200): sold for 250, +50 when it becomes euro
    CryptoFiscal.Disposal usdt = one(ds, CryptoFiscal.Operation.STABLE_TO_EUR);
    assertTrue(usdt.taxable());
    same("200", usdt.cost());
    same("50", usdt.gain());
    same("150", taxable(ds));
    // the USDC still costs 200: selling everything today would realise 50 on it and 50 on the BTC
    same("200", r.cost().get("BINANCE|USDC").setScale(2, java.math.RoundingMode.HALF_UP));
    same("100", r.latentGain(rows, prices(), MAR));
  }

  @Test
  void aLotWithoutTheTimeIsSoldForEuroAndTheCostOfTheMarketViewStays() {
    List<CryptoMovement> rows = new BinanceCryptoImporter().read(HISTORY);
    rows.forEach(m -> m.setTradedAt(null));
    assertNull(rows.get(0).getTradedAt());
    List<CryptoFiscal.Disposal> ds = CryptoFiscal.walk(rows, prices(), ONLY_TO_EURO, MAR).disposals();
    // no trades are known: every lot sold counts as sold for euro (the safe side), as in the market view
    assertTrue(ds.stream().allMatch(CryptoFiscal.Disposal::taxable));
    assertTrue(ds.stream().allMatch(d -> d.operation() == CryptoFiscal.Operation.CRYPTO_TO_EUR
        || d.operation() == CryptoFiscal.Operation.STABLE_TO_EUR));
    BigDecimal market = CryptoPortfolio.sales(rows, prices(), MAR).stream().map(CryptoPortfolio.Sale::gain)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    same(market.toPlainString(), taxable(ds));
  }

  @Test
  void aTradeIntoTwoClassesIsSplitByValue() {
    // 0.01 BTC (cost 400, worth 500) into 250 EUR and 0.125 ETH (250): half taxable (+50), half carried (cost 200)
    String csv = String.join("\n",
        "\"User ID\",\"Time\",\"Account\",\"Operation\",\"Coin\",\"Change\",\"Remark\"",
        "\"1\",\"2026-01-10 10:05:00\",\"Spot\",\"Transaction Buy\",\"BTC\",\"0.01\",\"\"",
        "\"1\",\"2026-01-10 10:05:00\",\"Spot\",\"Transaction Spend\",\"EUR\",\"-400\",\"\"",
        "\"1\",\"2026-03-01 09:00:00\",\"Spot\",\"Transaction Sold\",\"BTC\",\"-0.01\",\"\"",
        "\"1\",\"2026-03-01 09:00:00\",\"Spot\",\"Transaction Revenue\",\"EUR\",\"250\",\"\"",
        "\"1\",\"2026-03-01 09:00:00\",\"Spot\",\"Transaction Revenue\",\"ETH\",\"0.125\",\"\"") + "\n";
    List<CryptoMovement> rows = new BinanceCryptoImporter().read(csv);
    // the euro is not all that came in: the BTC is not valued at 250 by the importer, but at its price (500)
    assertNull(rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.SELL && m.getDay().equals(MAR))
        .findFirst().orElseThrow().getValue());
    CryptoFiscal.Result r = CryptoFiscal.walk(rows, prices(), CryptoFiscal.Rule.AGENZIA, MAR);
    same("50", one(r.disposals(), CryptoFiscal.Operation.CRYPTO_TO_EUR).gain());
    assertFalse(one(r.disposals(), CryptoFiscal.Operation.CRYPTO_TO_CRYPTO).taxable());
    same("200", r.cost().get("BINANCE|ETH").setScale(2, java.math.RoundingMode.HALF_UP));
  }
}
