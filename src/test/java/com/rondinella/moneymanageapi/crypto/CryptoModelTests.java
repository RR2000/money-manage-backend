package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The crypto part of a Revolut statement, the holdings and gains from the movements, and a recorded answer of the price
 * source. Made-up rows; no crypto service is called.
 */
public class CryptoModelTests {

  public static final String STATEMENT = String.join("\n",
      "Personal Account (EUR),,,,,,,,,",
      "Transaction statement,,,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees,,",
      "\"Aug 20, 2021\",Top-up,Top up,€100.00,€100.00,€0.00,€0.00,€0.00,,",
      "Crypto Transaction Statements,,,,,,,,,",
      "Transaction statement (only sales),,,,,,,,,",
      "Date (of Sale),Date (of Purchase),Description & symbol,Age of units,Units sold,Unit price (on Sale date),"
          + "Unit price (on Purchase date),Value (of Sale),Value (of Purchase),Capital gains",
      "25.08.26,15.11.22,AAA,3 years,2.5,+ €0.08,- €0.52,+ €0.20,- €1.30,-€1.10",
      "28.08.26,15.11.22,BBB,3 years,0.04,+ €0.75,- €6.00,+ €0.03,- €0.24,-€0.21",
      "Transaction statement (only acquisitions),,,,,,,,,",
      "Purchase date,Description & symbol,Units purchased,Unit price,Purchase value,Fees,,,,",
      "31.08.26,STB,0.000004,€0.00,€0.00,€0.00,,,,",
      "Transaction statement (only deposits),,,,,,,,,",
      "Deposit date,Description & symbol,Units deposited,Unit price,Deposited value,Fees,,,,",
      "25.08.26,STB,\"1,000.00\",€0.86,€860.00,€0.00,,,,",
      "Transaction statement (only acquisitions via Learn & Earn),,,,,,,,,",
      "Receipt date,Description & symbol,Units received,Unit price,Received value,Fees,,,,",
      "15.11.22,BBB,0.04,€6.00,€0.24,€0.00,,,,",
      "Transaction statement (only acquisitions via Staking),,,,,,,,,",
      "Receipt date,Description & symbol,Units received,Unit price,Received value,Fees,,,,",
      "12.12.25,BBB,0.0001,€1.70,€0.00,€0.00,,,,",
      "12.12.25,BBB,0.0001,€1.70,€0.00,€0.00,,,,");

  @Test
  void theCryptoPartOfTheStatement() {
    List<CryptoMovement> rows = new RevolutCryptoImporter().read(STATEMENT);
    Map<String, Long> byKind = new TreeMap<>();
    rows.forEach(m -> byKind.merge(m.getKind().name(), 1L, Long::sum));
    // the AAA lot was bought before what the statement shows: an implied purchase; the BBB lot came from Learn & Earn
    assertEquals(Map.of("BUY", 1L, "DEPOSIT", 1L, "IMPLIED_BUY", 1L, "LEARN_REWARD", 1L, "SELL", 2L,
        "STAKING_REWARD", 2L), byKind);
    CryptoMovement implied = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.IMPLIED_BUY).findFirst().orElseThrow();
    assertEquals("AAA", implied.getAsset());
    assertEquals(LocalDate.of(2022, 11, 15), implied.getDay());
    assertEquals(0, new BigDecimal("1.30").compareTo(implied.getValue()));
    CryptoMovement deposit = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.DEPOSIT).findFirst().orElseThrow();
    assertEquals(0, new BigDecimal("1000.00").compareTo(deposit.getUnits()));
    // stable keys: the same file gives the same keys; two equal rows have two keys
    List<String> again = new RevolutCryptoImporter().read(STATEMENT).stream().map(CryptoMovement::getKey).toList();
    assertEquals(rows.stream().map(CryptoMovement::getKey).toList(), again);
    List<CryptoMovement> staking = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.STAKING_REWARD).toList();
    assertNotEquals(staking.get(0).getKey(), staking.get(1).getKey());
  }

  @Test
  void holdingsValuesAndGains() {
    List<CryptoMovement> rows = new RevolutCryptoImporter().read(STATEMENT);
    NavigableMap<LocalDate, BigDecimal> stb = new TreeMap<>(Map.of(LocalDate.of(2026, 11, 30), new BigDecimal("0.92")));
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = Map.of("STB", stb);
    LocalDate today = LocalDate.of(2026, 12, 2);
    List<CryptoPortfolio.Holding> h = CryptoPortfolio.holdings(rows, prices, today);
    // AAA all sold; BBB: 0.04 in, 0.04 sold, 0.0002 staked; STB: 1000.000004
    assertEquals("STB", h.getFirst().asset());
    assertEquals(0, new BigDecimal("920.00").compareTo(h.getFirst().value()), "the stored price of the last day");
    assertEquals(0, new BigDecimal("860.00").compareTo(h.getFirst().cost()));
    CryptoPortfolio.Holding bbb = h.stream().filter(x -> x.asset().equals("BBB")).findFirst().orElseThrow();
    assertEquals(0, new BigDecimal("0.0002").compareTo(bbb.units()));
    assertEquals(0, new BigDecimal("0.75").compareTo(bbb.price()), "no stored price: the last unit price seen (the sale)");
    assertTrue(h.stream().noneMatch(x -> x.asset().equals("AAA")));
    CryptoPortfolio.Totals t = CryptoPortfolio.totals(rows, prices, h, today);
    assertEquals(0, new BigDecimal("-1.31").compareTo(t.realised()), "0.20 - 1.30 + 0.03 - 0.24");
    assertEquals(0, new BigDecimal("0.24").compareTo(t.income()));
    // before the deposit and the sales: AAA (2.5 at its purchase price 0.52) and BBB (0.0402 at 1.70), no STB
    assertEquals(0, new BigDecimal("1.37").compareTo(CryptoPortfolio.valueOn(rows, prices, LocalDate.of(2026, 8, 1))));
  }

  /**
   * The valuer made ready once gives every day the same value as the walk made again for that day, to the scale:
   * made-up movements over three accounts and four assets, with transfers between the accounts (some with a deposit
   * dated before its withdrawal, some in the same chain transaction), sales, fees and rewards.
   */
  @Test
  void theValuerMadeOnceGivesTheSameValueOfEveryDay() {
    java.util.Random random = new java.util.Random(20261204);
    String[] sources = {"BINANCE", "REVOLUT", "BSC main"};
    String[] assets = {"BTC", "BNB", "USDC", "KABOSU"};
    CryptoMovement.Kind[] kinds = {CryptoMovement.Kind.BUY, CryptoMovement.Kind.SELL, CryptoMovement.Kind.FEE,
        CryptoMovement.Kind.STAKING_REWARD, CryptoMovement.Kind.DEPOSIT, CryptoMovement.Kind.WITHDRAWAL};
    LocalDate first = LocalDate.of(2021, 1, 1);
    List<CryptoMovement> rows = new java.util.ArrayList<>();
    for (int i = 0; i < 500; i++) {
      LocalDate day = first.plusDays(random.nextInt(1800));
      String asset = assets[random.nextInt(assets.length)];
      String units = String.valueOf(1 + random.nextInt(1000) / 100.0);
      CryptoMovement m = mv(sources[random.nextInt(sources.length)], kinds[random.nextInt(kinds.length)], day, asset,
          units, i);
      if (random.nextBoolean()) {
        m.setUnitPrice(new BigDecimal(1 + random.nextInt(500)));
      }
      rows.add(m);
      if (i % 5 == 0) {
        // a transfer to another account, the deposit a day before, the same day or two days after
        String from = m.getSource();
        String to = sources[(java.util.Arrays.asList(sources).indexOf(from) + 1) % sources.length];
        CryptoMovement out = mv(from, CryptoMovement.Kind.WITHDRAWAL, day, asset, units, 1000 + i);
        CryptoMovement in = mv(to, CryptoMovement.Kind.DEPOSIT, day.plusDays(random.nextInt(4) - 1), asset, units, 2000 + i);
        if (i % 10 == 0) {
          out.setChainTx("0x" + i);
          in.setChainTx("0x" + i);
        }
        rows.add(out);
        rows.add(in);
      }
    }
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = new java.util.HashMap<>();
    for (String asset : List.of("BTC", "BNB", "USDC")) {
      NavigableMap<LocalDate, BigDecimal> series = new TreeMap<>();
      for (LocalDate d = first.plusDays(30); d.isBefore(first.plusDays(1900)); d = d.plusDays(7)) {
        series.put(d, new BigDecimal(1 + random.nextInt(60000)).movePointLeft(2));
      }
      prices.put(asset, series);
    }
    CryptoPortfolio.Valuer valuer = new CryptoPortfolio.Valuer(rows, prices);
    int nonZero = 0;
    for (LocalDate day = first.minusDays(3); day.isBefore(first.plusDays(1830)); day = day.plusDays(1)) {
      BigDecimal old = CryptoPortfolio.valueOn(rows, prices, day);
      assertEquals(old, valuer.valueOn(day), day.toString());
      nonZero += old.signum() != 0 ? 1 : 0;
    }
    assertTrue(nonZero > 1000, "most days hold something: " + nonZero);
    assertTrue(CryptoPortfolio.transfers(rows).size() > 50, "the transfers are paired");

    // as the net worth asks: the month ends and today, then 30 days ago (a day before the last: the walk starts again)
    LocalDate today = first.plusDays(1700);
    CryptoPortfolio.Valuer chart = new CryptoPortfolio.Valuer(rows, prices);
    List<LocalDate> asked = new java.util.ArrayList<>(com.rondinella.moneymanageapi.networth.NetWorth.days(first, today));
    asked.add(today.minusDays(30));
    for (LocalDate day : asked) {
      assertEquals(CryptoPortfolio.valueOn(rows, prices, day), chart.valueOn(day), day.toString());
    }
    // any order, the same day twice
    CryptoPortfolio.Valuer shuffled = new CryptoPortfolio.Valuer(rows, prices);
    for (int i = 0; i < 300; i++) {
      LocalDate day = first.plusDays(random.nextInt(1830) - 3);
      assertEquals(CryptoPortfolio.valueOn(rows, prices, day), shuffled.valueOn(day), day.toString());
      assertEquals(CryptoPortfolio.valueOn(rows, prices, day), shuffled.valueOn(day), "again " + day);
    }
  }

  private static CryptoMovement mv(String source, CryptoMovement.Kind kind, LocalDate day, String asset, String units,
                                   int n) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(source);
    m.setKind(kind);
    m.setDay(day);
    m.setAsset(asset);
    m.setUnits(new BigDecimal(units));
    m.setKey(source + kind + day + n);
    return m;
  }

  @Test
  void aRecordedAnswerOfThePriceSource() {
    String body = "{\"prices\":[[1764547200000,0.9201],[1764633600000,0.9187],[1764640000000,0.9190]],"
        + "\"market_caps\":[],\"total_volumes\":[]}";
    Map<LocalDate, BigDecimal> days = CryptoPrices.parse(body);
    assertEquals(2, days.size());
    assertEquals(0, new BigDecimal("0.9190").compareTo(days.get(LocalDate.of(2025, 12, 2))), "the last price of the day");
  }

  @Test
  void aBusyPriceSourceIsWaitedFor() {
    assertEquals(30, CryptoPrices.retryAfter("30"));
    // missing, an HTTP date or nonsense: a minute
    assertEquals(60, CryptoPrices.retryAfter(null));
    assertEquals(60, CryptoPrices.retryAfter("Wed, 03 Dec 2026 01:00:00 GMT"));
    assertEquals(60, CryptoPrices.retryAfter("0"));
  }
}
