package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The wallets' history without the network: made-up indexer answers, made-up addresses and tokens. */
class WalletHistoryTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String WALLET = "0x00000000000000000000000000000000000000aa";
  private static final String PAIR = "0x00000000000000000000000000000000000000bb";
  private static final String GOOD = "0x00000000000000000000000000000000000000c1";
  private static final String AIRDROP = "0x00000000000000000000000000000000000000c2";
  private static final String HASH1 = "0x" + "1".repeat(64);
  private static final String HASH2 = "0x" + "2".repeat(64);
  private static final String HASH3 = "0x" + "3".repeat(64);

  private static CryptoWalletTransfer t(String hash, String contract, String direction, long raw, Long feeWei, Instant at) {
    CryptoWalletTransfer x = new CryptoWalletTransfer();
    x.setWalletId(1L);
    x.setHash(hash);
    x.setContract(contract);
    x.setDirection(direction);
    x.setRaw(BigInteger.valueOf(raw));
    x.setFeeWei(feeWei == null ? null : BigInteger.valueOf(feeWei));
    x.setAt(at);
    x.setRef(hash + ":" + contract + ":" + direction);
    return x;
  }

  @Test
  void anIndexerAnswerBecomesTransfersWithTheGasOfWhatTheWalletSent() throws Exception {
    String body = """
        {"jsonrpc":"2.0","id":1,"result":{"pageKey":"abc_1","transfers":[
         {"category":"external","hash":"%s","blockNum":"0x6fad99","blockTimeStamp":1620730828,"from":"%s","to":"%s",
          "value":"0xde0b6b3a7640000","gasUsed":"0x5208","gasPrice":"0x12a05f200","traceIndex":0,"asset":"BNB"},
         {"category":"20","hash":"%s","blockNum":"0x6fad9a","blockTimeStamp":1620730831,"from":"%s","to":"%s",
          "value":"0x00000000000000000000000000000000000000000000001f7f8cc184a4f80000","contractAddress":"%s",
          "logIndex":7,"asset":"GOOD","name":"Good Token"},
         {"category":"internal","hash":"%s","blockNum":"0x6fad9b","blockTimeStamp":1620730832,"from":"%s","to":"%s",
          "value":"0x1","gasUsed":"0x5208","gasPrice":"0x12a05f200","traceIndex":3,"asset":"BNB","receiptsStatus":0},
         {"category":"721","hash":"%s","blockNum":"0x1","blockTimeStamp":1,"from":"%s","to":"%s","value":"0x1"}]}}
        """.formatted(HASH1, WALLET, PAIR, HASH2, WALLET, PAIR, GOOD.toUpperCase().replace("0X", "0x"), HASH2, WALLET, PAIR,
            HASH3, WALLET, PAIR);
    BscIndexer.Page page = BscIndexer.parse(BscIndexer.result(body), WALLET, true);
    assertEquals("abc_1", page.pageKey());
    // the NFT row is not read; the internal BNB is, without a fee (the gas is on the external row)
    assertEquals(3, page.transfers().size());
    assertNull(page.transfers().get(2).getContract());
    assertNull(page.transfers().get(2).getFeeWei());
    assertEquals(BigInteger.ZERO, page.transfers().get(2).getRaw(), "a failed transaction moved nothing");
    CryptoWalletTransfer bnb = page.transfers().get(0);
    assertNull(bnb.getContract());
    assertEquals(new BigInteger("1000000000000000000"), bnb.getRaw());
    assertEquals(BigInteger.valueOf(21000L * 5_000_000_000L), bnb.getFeeWei(), "gas used x gas price");
    assertEquals(PAIR, bnb.getCounterparty());
    CryptoWalletTransfer token = page.transfers().get(1);
    assertEquals(GOOD, token.getContract(), "kept lower case");
    assertNull(token.getFeeWei(), "the gas is on the BNB row of the transaction only");
    assertEquals("GOOD", page.names().get(GOOD)[0]);
    // an error of the indexer: its kind, never the request
    BscIndexer.IndexerException e = assertThrows(BscIndexer.IndexerException.class, () -> BscIndexer.result(
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32005,\"message\":\"daily request limit reached\"}}"));
    assertEquals("RATE_LIMIT", e.code);
  }

  @Test
  void spamSignsWithoutTheNetwork() {
    assertTrue(TokenRules.spamText("CLAIM", "Visit https://bad.example to claim"));
    assertTrue(TokenRules.spamText("$ AirDrop", null));
    assertTrue(TokenRules.spamText("X", "go to t.me/somewhere"));
    assertFalse(TokenRules.spamText("KABOSU", "Kabosu"));
    assertFalse(TokenRules.spamText("BOMB", "bomb.money"), "a dot is not a link by itself");

    Instant day = Instant.parse("2021-05-10T10:00:00Z");
    List<CryptoWalletTransfer> rows = List.of(
        // bought: BNB out with gas and the token in, same transaction
        t(HASH1, null, CryptoWalletTransfer.OUT, 1_000, 21_000L, day),
        t(HASH1, GOOD, CryptoWalletTransfer.IN, 5_000, null, day),
        // dropped in by someone else, never moved
        t(HASH2, AIRDROP, CryptoWalletTransfer.IN, 9_000, null, day));
    assertEquals(Set.of(AIRDROP), TokenRules.unsolicited(rows));
  }

  @Test
  void theVerdictFromWhatTheSourcesSaid() {
    StringBuilder r = new StringBuilder();
    assertEquals(CryptoWalletToken.Verdict.SPAM, TokenRules.verdict(new TokenRules.Checks(true, false, "x", null, null, null, true), r));
    assertEquals("HONEYPOT", r.toString());
    assertEquals(CryptoWalletToken.Verdict.UNPRICED,
        TokenRules.verdict(new TokenRules.Checks(false, false, null, new BigDecimal("1e6"), new BigDecimal("1e6"), BigDecimal.ONE, true), new StringBuilder()));
    // a price id, big reserves but no trading (the case of an old meme token): illiquid
    assertEquals(CryptoWalletToken.Verdict.ILLIQUID, TokenRules.verdict(new TokenRules.Checks(false, false, "kabosu",
        new BigDecimal("1609511.36"), new BigDecimal("2.87"), new BigDecimal("2.4e-9"), true), new StringBuilder()));
    assertEquals(CryptoWalletToken.Verdict.VALUED, TokenRules.verdict(new TokenRules.Checks(false, false, "good",
        new BigDecimal("80000"), new BigDecimal("5000"), BigDecimal.ONE, true), new StringBuilder()));
  }

  @Test
  void theUsersChoiceIsOnTopOfTheVerdict() {
    CryptoWalletToken t = token(GOOD, "KABOSU", CryptoWalletToken.Verdict.ILLIQUID);
    assertFalse(t.counted());
    t.setChoice(CryptoWalletToken.Choice.WHITELIST);
    assertTrue(t.counted());
    CryptoWalletToken v = token(AIRDROP, "GOOD", CryptoWalletToken.Verdict.VALUED);
    assertTrue(v.counted());
    v.setChoice(CryptoWalletToken.Choice.SPAM);
    assertFalse(v.counted());
  }

  @Test
  void assetNamesNeverTakeAListedOne() {
    Map<String, String> listed = Map.of("USDT", "0x55d398326f99059ff775485246999027b3197955");
    CryptoWalletToken fake = token(AIRDROP, "USDT", CryptoWalletToken.Verdict.VALUED);
    assertEquals("USDT_00C2", TokenRules.asset(fake, listed, List.of(fake)));
    CryptoWalletToken real = token("0x55d398326f99059ff775485246999027b3197955", "BSC-USD", CryptoWalletToken.Verdict.VALUED);
    assertEquals("USDT", TokenRules.asset(real, listed, List.of(real)));
    assertEquals("KABOSU", TokenRules.asset(token(GOOD, "Kabosu", CryptoWalletToken.Verdict.ILLIQUID), listed, List.of()));
    assertEquals("TOKEN", TokenRules.cleanSymbol("éé"));
  }

  @Test
  void movementsBeforeTheFirstReadingOfBnbAndCountedTokensOnly() {
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    Instant may = Instant.parse("2021-05-10T10:00:00Z");
    Instant today = Instant.parse("2026-12-03T10:00:00Z");
    List<CryptoWalletTransfer> rows = List.of(
        // 2 BNB in first (from an exchange)
        t("0x" + "4".repeat(64), null, CryptoWalletTransfer.IN, 2_000_000_000_000_000_000L, null, may.minusSeconds(3600)),
        t(HASH1, null, CryptoWalletTransfer.OUT, 1_000_000_000_000_000_000L, 105_000_000_000_000L, may),
        t(HASH1, GOOD, CryptoWalletTransfer.IN, 2_500_000_000L, null, may),
        t(HASH2, AIRDROP, CryptoWalletTransfer.IN, 9_000, null, may),
        // after the first reading: the readings tell
        t(HASH3, null, CryptoWalletTransfer.IN, 5, null, today));
    CryptoWalletToken good = token(GOOD, "GOOD", CryptoWalletToken.Verdict.VALUED);
    good.setDecimals(9);
    List<CryptoMovement> m = WalletHistory.movements(w, rows, LocalDate.of(2026, 12, 3), Map.of(GOOD, good),
        Map.of(GOOD, "GOOD"));
    assertEquals(4, m.size(), m.stream().map(x -> x.getKind() + " " + x.getAsset()).toList().toString());
    assertEquals(CryptoMovement.Kind.DEPOSIT, m.get(0).getKind());
    assertEquals(CryptoMovement.Kind.FEE, m.get(1).getKind());
    assertEquals(0, new BigDecimal("0.000105").compareTo(m.get(1).getUnits()));
    // BNB given and GOOD received in one transaction: a swap, SELL and BUY at the time of the block
    assertEquals(CryptoMovement.Kind.SELL, m.get(2).getKind());
    assertEquals("BNB", m.get(2).getAsset());
    assertEquals(0, BigDecimal.ONE.compareTo(m.get(2).getUnits()));
    assertEquals(m.get(2).getTradedAt(), m.get(3).getTradedAt());
    assertEquals(CryptoMovement.Kind.BUY, m.get(3).getKind());
    assertEquals("GOOD", m.get(3).getAsset());
    assertEquals(0, new BigDecimal("2.5").compareTo(m.get(3).getUnits()));
    assertEquals("BSC main", m.get(3).getSource());
    // the airdrop is no movement at all: no units, no income
    assertTrue(m.stream().noneMatch(x -> x.getKey().contains(AIRDROP)));
  }

  @Test
  void anAssetThatWouldGoBelowZeroKeepsNoHistory() {
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    Instant may = Instant.parse("2021-05-10T10:00:00Z");
    CryptoWalletToken good = token(GOOD, "GOOD", CryptoWalletToken.Verdict.VALUED);
    good.setDecimals(0);
    List<CryptoWalletTransfer> rows = List.of(
        // BNB: 1 out with nothing in before (the BNB a swap paid out was not seen)
        t(HASH1, null, CryptoWalletTransfer.OUT, 1_000_000_000_000_000_000L, null, may),
        t(HASH1, GOOD, CryptoWalletTransfer.IN, 5, null, may),
        t(HASH2, GOOD, CryptoWalletTransfer.OUT, 5, null, may));
    List<CryptoMovement> m = WalletHistory.movements(w, rows, null, Map.of(GOOD, good), Map.of(GOOD, "GOOD"));
    assertEquals(List.of("GOOD", "GOOD"), m.stream().map(CryptoMovement::getAsset).toList());
  }

  @Test
  void theChecksOfTheSourcesFromRecordedAnswers() {
    TokenChecks c = new TokenChecks("https://goplus.test/?c=", "https://gt.test/");
    c.pauseMs = 0;
    c.busyWaitMs = 0;
    c.get = url -> url.startsWith("https://goplus.test")
        ? new TokenChecks.Reply(200, "{\"code\":1,\"result\":{\"" + GOOD + "\":{\"is_honeypot\":\"0\",\"is_airdrop_scam\":\"0\"}}}")
        : new TokenChecks.Reply(200, "{\"data\":{\"attributes\":{\"coingecko_coin_id\":\"good-token\",\"price_usd\":\"0.5\","
            + "\"total_reserve_in_usd\":\"123456.789\",\"volume_usd\":{\"h24\":\"4321.5\"}}}}");
    TokenRules.Checks r = c.check(GOOD);
    assertFalse(r.honeypot());
    assertEquals("good-token", r.priceId());
    assertEquals(0, new BigDecimal("123456.789").compareTo(r.liquidityUsd()));
    assertEquals(0, new BigDecimal("4321.5").compareTo(r.volumeUsd()));
    assertTrue(r.complete());
    // a source that does not answer: unknown, not spam, and incomplete (judged again later), after two more calls
    java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
    c.get = url -> {
      calls.incrementAndGet();
      return url.startsWith("https://gt.test") ? new TokenChecks.Reply(429, "") : new TokenChecks.Reply(-1, null);
    };
    TokenRules.Checks none = c.check(GOOD);
    assertFalse(none.honeypot());
    assertNull(none.priceId());
    assertFalse(none.complete());
    assertEquals(6, calls.get());
    // a token GeckoTerminal does not know (404) is a complete answer: no price
    c.get = url -> url.startsWith("https://gt.test") ? new TokenChecks.Reply(404, "{}")
        : new TokenChecks.Reply(200, "{\"code\":1,\"result\":{}}");
    assertTrue(c.check(GOOD).complete());
    assertThrows(IllegalArgumentException.class, () -> c.check("https://evil.example"));
    assertTrue(JSON != null);
  }

  @Test
  void quantitiesAreHexWith0xAndDecimalWithout() {
    assertEquals(BigInteger.valueOf(21000), BscIndexer.parseHexOrNull("0x5208"));
    // NodeReal's gasUsed and gasPrice: decimal (read as hex they made 818 BNB of gas out of 2)
    assertEquals(BigInteger.valueOf(21000), BscIndexer.parseHexOrNull("21000"));
    assertEquals(new BigInteger("5000000000"), BscIndexer.parseHexOrNull("5000000000"));
    assertNull(BscIndexer.parseHexOrNull("12ab"));
    assertEquals(BigInteger.ZERO, BscIndexer.parseHexOrNull("0x"));
  }

  @Test
  void spamIsDecidedPerTokenAndEveryOtherTokenIsInTheHistory() {
    CryptoWalletToken meme = token(GOOD, "MEME", CryptoWalletToken.Verdict.UNPRICED);
    assertTrue(meme.inHistory(), "dead or illiquid today: still in the history");
    assertFalse(meme.counted(), "but not in today's total");
    assertFalse(token(AIRDROP, "X", CryptoWalletToken.Verdict.SPAM).inHistory());
    CryptoWalletToken hidden = token(GOOD, "MEME", CryptoWalletToken.Verdict.VALUED);
    hidden.setChoice(CryptoWalletToken.Choice.HIDDEN);
    assertFalse(hidden.inHistory());
  }

  @Test
  void aPastDayIsPricedByTheMarketThenTheOwnSwapForThirtyDaysThenZeroNeverByALaterDay() {
    LocalDate d1 = LocalDate.of(2021, 5, 10);
    LocalDate today = LocalDate.of(2026, 12, 3);
    java.util.TreeMap<LocalDate, BigDecimal> implied = new java.util.TreeMap<>(Map.of(d1, new BigDecimal("0.002")));
    java.util.NavigableMap<LocalDate, BigDecimal> s = WalletPrices.series(null, implied, today, false);
    CryptoPortfolio.Pricer p = new CryptoPortfolio.Pricer(List.of(), Map.of("MEME", s));
    assertEquals(0, BigDecimal.ZERO.compareTo(p.on("MEME", d1.minusDays(1))), "before the first price: 0, not a later price");
    assertEquals(0, new BigDecimal("0.002").compareTo(p.on("MEME", d1.plusDays(30))));
    assertEquals(0, BigDecimal.ZERO.compareTo(p.on("MEME", d1.plusDays(31))), "the swap's price stands 30 days");
    assertEquals(0, BigDecimal.ZERO.compareTo(p.on("MEME", today)), "not counted today: 0 today");

    // a market from 2025 only (CoinGecko's year): before it, the own swaps, and today the market if counted
    java.util.TreeMap<LocalDate, BigDecimal> market = new java.util.TreeMap<>(Map.of(LocalDate.of(2025, 12, 4),
        new BigDecimal("0.000000002"), today, new BigDecimal("0.0000000021")));
    java.util.NavigableMap<LocalDate, BigDecimal> k = WalletPrices.series(market, implied, today, true);
    CryptoPortfolio.Pricer q = new CryptoPortfolio.Pricer(List.of(), Map.of("KABOSU", k));
    assertEquals(0, BigDecimal.ZERO.compareTo(q.on("KABOSU", LocalDate.of(2024, 1, 1))));
    assertEquals(0, new BigDecimal("0.0000000021").compareTo(q.on("KABOSU", today)));
    // the market too far from the own swaps on the same days is another coin: not used
    java.util.TreeMap<LocalDate, BigDecimal> other = new java.util.TreeMap<>(Map.of(d1, new BigDecimal("5")));
    assertFalse(WalletPrices.trusted(other, implied));
    assertEquals(0, new BigDecimal("0.002").compareTo(WalletPrices.series(other, implied, today, true).get(d1)));
    // BTCB is BTC
    java.util.TreeMap<LocalDate, BigDecimal> btc = new java.util.TreeMap<>(Map.of(d1, new BigDecimal("40000")));
    assertEquals(btc, WalletPrices.market("BTCB", Map.of("BTC", btc)));
  }

  @Test
  void theOwnSwapsGiveThePriceOfATokenWithoutAMarket() {
    Map<String, List<WalletPrices.Leg>> legs = Map.of(
        "a", List.of(new WalletPrices.Leg("BNB", new BigDecimal("2"), false), new WalletPrices.Leg("MEME", new BigDecimal("1000"), true)),
        // two tokens in one transaction: no price from it
        "b", List.of(new WalletPrices.Leg("BNB", BigDecimal.ONE, false), new WalletPrices.Leg("MEME", BigDecimal.TEN, true),
            new WalletPrices.Leg("X", BigDecimal.ONE, true)));
    LocalDate d = LocalDate.of(2021, 5, 10);
    Map<String, java.util.NavigableMap<LocalDate, BigDecimal>> stored = Map.of("BNB",
        new java.util.TreeMap<>(Map.of(d, new BigDecimal("500"))));
    Map<String, java.util.NavigableMap<LocalDate, BigDecimal>> p = WalletPrices.implied(legs, Map.of("a", d, "b", d),
        List.of("BNB"), stored);
    // 2 BNB x 500 / 1000 units
    assertEquals(0, BigDecimal.ONE.compareTo(p.get("MEME").get(d)));
    assertEquals(1, p.size());
  }

  @Test
  void aTokenWhoseTransfersDoNotAddUpFollowsItsBalanceOnTheChain() {
    // a reflection token: bought 1000, the balance grew to 1100 by itself, sold 1050
    CryptoWalletTransfer buy = t(HASH1, GOOD, CryptoWalletTransfer.IN, 1000, null, Instant.parse("2021-05-10T10:00:00Z"));
    buy.setBlock(10L);
    CryptoWalletTransfer sell = t(HASH2, GOOD, CryptoWalletTransfer.OUT, 1050, null, Instant.parse("2021-05-20T10:00:00Z"));
    sell.setBlock(20L);
    assertEquals(BigInteger.valueOf(-50), WalletHistory.sum(List.of(buy, sell), GOOD));
    assertFalse(TokenRules.reconciles(BigInteger.valueOf(-50), BigInteger.valueOf(50), List.of(buy, sell), false));
    assertTrue(TokenRules.reconciles(BigInteger.valueOf(50), BigInteger.valueOf(50), List.of(buy, sell), false));
    // BNB: the gas of a transaction not given is a little dust
    assertTrue(TokenRules.reconciles(new BigInteger("1000000000000000"), BigInteger.ZERO, List.of(), true));
    // rebuilt: the balances after each block
    buy.setBalanceAfter(BigInteger.valueOf(1000));
    sell.setBalanceAfter(BigInteger.valueOf(50));
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    CryptoWalletToken good = token(GOOD, "GOOD", CryptoWalletToken.Verdict.UNPRICED);
    good.setDecimals(0);
    List<CryptoMovement> m = WalletHistory.movements(w, List.of(buy, sell), null, Map.of(GOOD, good), Map.of(GOOD, "GOOD"));
    // the transfers as they are; the 100 the balance grew by itself before the sale: reflections
    assertEquals(List.of("DEPOSIT 1000", "EARN_REWARD 100", "WITHDRAWAL 1050"),
        m.stream().map(x -> x.getKind() + " " + x.getUnits().stripTrailingZeros().toPlainString()).toList());
  }

  /**
   * The case of 11/05/2021 (made-up addresses, units in billions as on the chain, no decimals): a reflection token
   * bought, then sold for a stablecoin when the reflections since the buy were more than the units sold, so its balance
   * went up in the block of the sale. The sale is a sale (the swap is seen), the reflections a reward of their own, the
   * token's fee on another sale a fee: nothing came from outside but the BNB that bought the token.
   */
  @Test
  void aReflectionTokenSoldWhileItsBalanceGrewIsASwapNotADeposit() {
    String busd = "0x00000000000000000000000000000000000000d1";
    Instant may10 = Instant.parse("2021-05-10T20:00:00Z");
    Instant may11 = Instant.parse("2021-05-11T11:00:00Z");
    Instant may12 = Instant.parse("2021-05-12T21:52:00Z");
    CryptoWalletTransfer bnbIn = t(HASH1, null, CryptoWalletTransfer.IN, 3_000_000_000_000_000_000L, null, may10.minusSeconds(3600));
    bnbIn.setBlock(1L);
    CryptoWalletTransfer bnbOut = t(HASH2, null, CryptoWalletTransfer.OUT, 3_000_000_000_000_000_000L, null, may10);
    bnbOut.setBlock(2L);
    CryptoWalletTransfer buy = t(HASH2, GOOD, CryptoWalletTransfer.IN, 7352, null, may10);
    buy.setBlock(2L);
    buy.setBalanceAfter(BigInteger.valueOf(7352));
    // 581 sold for 18,253 BUSD: the balance went from 7,352 to 7,685 (914 of reflections in 15 hours)
    CryptoWalletTransfer sell = t(HASH3, GOOD, CryptoWalletTransfer.OUT, 581, null, may11);
    sell.setBlock(3L);
    sell.setBalanceAfter(BigInteger.valueOf(7685));
    CryptoWalletTransfer busdIn = t(HASH3, busd, CryptoWalletTransfer.IN, 18253, null, may11);
    busdIn.setBlock(3L);
    // 2,765 sold: the balance fell by 2,867 (the token's fee on the sale, less the reflections since)
    String hash4 = "0x" + "4".repeat(64);
    CryptoWalletTransfer sell2 = t(hash4, GOOD, CryptoWalletTransfer.OUT, 2765, null, may12);
    sell2.setBlock(4L);
    sell2.setBalanceAfter(BigInteger.valueOf(4818));
    CryptoWalletTransfer busdIn2 = t(hash4, busd, CryptoWalletTransfer.IN, 40000, null, may12);
    busdIn2.setBlock(4L);
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    CryptoWalletToken good = token(GOOD, "GOOD", CryptoWalletToken.Verdict.VALUED);
    good.setDecimals(0);
    CryptoWalletToken stable = token(busd, "BUSD", CryptoWalletToken.Verdict.VALUED);
    stable.setDecimals(0);
    List<CryptoMovement> m = new java.util.ArrayList<>(WalletHistory.movements(w,
        List.of(bnbIn, bnbOut, buy, sell, busdIn, sell2, busdIn2), null,
        Map.of(GOOD, good, busd, stable), Map.of(GOOD, "GOOD", busd, "BUSD")));
    assertEquals(List.of("DEPOSIT BNB 3", "SELL BNB 3", "BUY GOOD 7352", "EARN_REWARD GOOD 914", "SELL GOOD 581",
            "BUY BUSD 18253", "SELL GOOD 2765", "FEE GOOD 102", "BUY BUSD 40000"),
        m.stream().map(x -> x.getKind() + " " + x.getAsset() + " " + x.getUnits().stripTrailingZeros().toPlainString()).toList());
    // the reflections: no income, at no cost
    CryptoMovement reward = m.get(3);
    assertEquals(0, reward.getValue().signum());
    // the accounts: only the 3 BNB came from outside (at 500), the sales are trades
    LocalDate d10 = LocalDate.of(2021, 5, 10);
    Map<String, java.util.NavigableMap<LocalDate, BigDecimal>> prices = Map.of(
        "BNB", new java.util.TreeMap<>(Map.of(d10, new BigDecimal("500"))),
        "BUSD", new java.util.TreeMap<>(Map.of(d10, new BigDecimal("0.82"))),
        "GOOD", new java.util.TreeMap<>(Map.of(d10, new BigDecimal("0.2"))));
    WalletPrices.valueSwaps(m, new CryptoPortfolio.Pricer(m, prices), "BSC ");
    CryptoPortfolio.Account a = CryptoPortfolio.accounts(m, prices, LocalDate.of(2021, 5, 13)).getFirst();
    assertEquals(0, new BigDecimal("1500.00").compareTo(a.inOutside()), a.toString());
    assertEquals(0, a.income().signum(), a.toString());
  }

  private static CryptoWalletToken token(String contract, String symbol, CryptoWalletToken.Verdict verdict) {
    CryptoWalletToken t = new CryptoWalletToken();
    t.setId(new CryptoWalletToken.Key("BSC", contract));
    t.setSymbol(symbol);
    t.setVerdict(verdict);
    return t;
  }
}
