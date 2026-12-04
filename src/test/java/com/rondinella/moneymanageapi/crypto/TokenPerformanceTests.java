package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the user made per token and on the wallets as a whole: made-up swaps, addresses and prices. */
class TokenPerformanceTests {

  private static final String WALLET = "0x00000000000000000000000000000000000000aa";
  private static final String OTHER_WALLET = "0x00000000000000000000000000000000000000ab";
  private static final String EXCHANGE = "0x00000000000000000000000000000000000000ee";
  private static final String PAIR = "0x00000000000000000000000000000000000000bb";
  private static final String MEME = "0x00000000000000000000000000000000000000c1";
  private static final String DUD = "0x00000000000000000000000000000000000000c2";
  private static final String SPAM = "0x00000000000000000000000000000000000000c3";
  private static final BigInteger E18 = BigInteger.TEN.pow(18);
  private static final LocalDate D1 = LocalDate.of(2021, 5, 10);
  private static final LocalDate D2 = LocalDate.of(2021, 5, 20);

  private static int n;

  private static CryptoWalletTransfer t(String hash, String contract, String dir, BigInteger raw, String counterparty, LocalDate day) {
    CryptoWalletTransfer x = new CryptoWalletTransfer();
    x.setWalletId(1L);
    x.setHash(hash);
    x.setContract(contract);
    x.setDirection(dir);
    x.setRaw(raw);
    x.setCounterparty(counterparty);
    x.setAt(day.atStartOfDay(TokenPerformance.ZONE).plusHours(12).toInstant());
    x.setBlock((long) ++n);
    x.setId((long) n);
    x.setRef(hash + ":" + n);
    return x;
  }

  private static CryptoWalletToken token(String contract, String symbol, CryptoWalletToken.Verdict verdict) {
    CryptoWalletToken k = new CryptoWalletToken();
    k.setId(new CryptoWalletToken.Key("BSC", contract));
    k.setSymbol(symbol);
    k.setVerdict(verdict);
    k.setDecimals(0);
    return k;
  }

  private static Map<String, NavigableMap<LocalDate, BigDecimal>> bnb() {
    return Map.of("BNB", new TreeMap<>(Map.of(D1, new BigDecimal("300"), D2, new BigDecimal("400"))));
  }

  @Test
  void theTokensHeMadeMoneyOnComeFirstAndNothingIsDropped() {
    List<CryptoWalletTransfer> rows = new ArrayList<>(List.of(
        // 1 BNB in from an exchange: money in from outside (300 EUR)
        t("0x01", null, "IN", E18, EXCHANGE, D1),
        // buys 1000 MEME for 0.5 BNB, sells them for 2 BNB: +650 EUR
        t("0x02", null, "OUT", E18.divide(BigInteger.TWO), PAIR, D1), t("0x02", MEME, "IN", BigInteger.valueOf(1000), PAIR, D1),
        t("0x03", MEME, "OUT", BigInteger.valueOf(1000), PAIR, D2), t("0x03", null, "IN", E18.multiply(BigInteger.TWO), PAIR, D2),
        // buys 10 DUD for 0.5 BNB, holds them, worthless
        t("0x04", null, "OUT", E18.divide(BigInteger.TWO), PAIR, D1), t("0x04", DUD, "IN", BigInteger.TEN, PAIR, D1),
        // an airdrop of spam, never sold
        t("0x05", SPAM, "IN", BigInteger.valueOf(5), "0x00000000000000000000000000000000000000dd", D1),
        // half a BNB to the other wallet: no money out
        t("0x06", null, "OUT", E18.divide(BigInteger.TWO), OTHER_WALLET, D2),
        // 1 BNB back to the exchange: money out (400 EUR)
        t("0x07", null, "OUT", E18, EXCHANGE, D2)));
    CryptoWalletToken spam = token(SPAM, "CLAIM", CryptoWalletToken.Verdict.SPAM);
    TokenPerformance.Result r = TokenPerformance.compute(rows,
        Map.of(MEME, token(MEME, "MEME", CryptoWalletToken.Verdict.UNPRICED), DUD, token(DUD, "DUD", CryptoWalletToken.Verdict.UNPRICED), SPAM, spam),
        Map.of(), Set.of(WALLET, OTHER_WALLET), bnb(), Map.of(), Map.of());
    assertEquals(List.of("MEME", "SPAM?", "DUD"), r.tokens().stream()
        .map(x -> x.symbol().equals("CLAIM") ? "SPAM?" : x.symbol()).toList());
    TokenPerformance.Row meme = r.tokens().getFirst();
    assertEquals(D1, meme.firstBuy());
    assertEquals(D2, meme.lastSell());
    assertEquals(0, new BigDecimal("150").compareTo(meme.inEur()));
    assertEquals(0, new BigDecimal("0.5").compareTo(meme.inBnb()));
    assertEquals(0, new BigDecimal("800").compareTo(meme.outEur()));
    assertEquals(0, new BigDecimal("650").compareTo(meme.realisedEur()));
    assertEquals(0, new BigDecimal("1.5").compareTo(meme.realisedBnb()));
    TokenPerformance.Row dud = r.tokens().getLast();
    assertEquals(0, new BigDecimal("0").compareTo(dud.realisedEur()), "held, nothing sold: nothing realised");
    assertEquals(0, BigDecimal.TEN.compareTo(dud.held()));
    TokenPerformance.Row s = r.tokens().get(1);
    assertTrue(s.spam());
    assertEquals(0, new BigDecimal("5").compareTo(s.unitsWithoutSwap()));
    // the wallets as a whole: 300 in, 400 out; the move to the other wallet is neither
    assertEquals(0, new BigDecimal("300").compareTo(r.flows().inEur()));
    assertEquals(0, new BigDecimal("400").compareTo(r.flows().outEur()));
    assertEquals(1, r.flows().deposits());
    assertEquals(1, r.flows().withdrawals());
    assertEquals(0, new BigDecimal("650").compareTo(r.realisedEur()));
  }

  private static CryptoMovement mv(String source, CryptoMovement.Kind kind, LocalDate day, String asset, String units) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(source);
    m.setKind(kind);
    m.setDay(day);
    m.setAsset(asset);
    m.setUnits(new BigDecimal(units));
    m.setKey(source + kind + day + units);
    return m;
  }

  @Test
  void transfersArePairedByTheSameChainTransactionThenTheSameUnitsThenTheClosest() {
    LocalDate d = LocalDate.of(2021, 5, 12);
    // a wallet send dated the next day (the chain's time zone) and two exact amounts within 1%
    CryptoMovement w1 = mv("BSC main", CryptoMovement.Kind.WITHDRAWAL, d.plusDays(1), "BUSD", "18443.62");
    CryptoMovement w2 = mv("BSC main", CryptoMovement.Kind.WITHDRAWAL, d, "BUSD", "18253.89");
    CryptoMovement d1 = mv("BINANCE", CryptoMovement.Kind.DEPOSIT, d, "BUSD", "18253.89");
    CryptoMovement d2 = mv("BINANCE", CryptoMovement.Kind.DEPOSIT, d, "BUSD", "18443.62");
    // between two wallets: the same chain transaction, whatever the units
    CryptoMovement w3 = mv("BSC main", CryptoMovement.Kind.WITHDRAWAL, d, "BNB", "1");
    w3.setChainTx("0xabc");
    CryptoMovement d3 = mv("BSC wallet 2", CryptoMovement.Kind.DEPOSIT, d, "BNB", "0.5");
    d3.setChainTx("0xabc");
    Map<CryptoMovement, CryptoMovement> t = CryptoPortfolio.transfers(List.of(w1, w2, d1, d2, w3, d3));
    assertTrue(t.get(d1) == w2, "the exact amount, not the first that fits");
    assertTrue(t.get(d2) == w1, "a day apart: still the same transfer");
    assertTrue(t.get(d3) == w3);
    // the deposit counts from its withdrawal's day
    assertEquals(d.plusDays(1), CryptoPortfolio.effectiveDay(d2, t));
  }

  /**
   * 08/05/2021 (made-up addresses, the units of the case): 2.033 BNB come into the main wallet from a third party, and
   * on the same day wallet 2 pays 2 BNB to a presale. The units are within 2%, but they are two transactions with two
   * other parties: no transfer between the wallets, one money in and one money out.
   */
  @Test
  void twoWalletMovesWithAlikeUnitsInTwoTransactionsAreNotATransfer() {
    LocalDate may8 = LocalDate.of(2021, 5, 8);
    CryptoMovement in = mv("BSC main", CryptoMovement.Kind.DEPOSIT, may8, "BNB", "2.033434764568922560");
    in.setChainTx("0x8618");
    in.setCounterparty(EXCHANGE);
    CryptoMovement presale = mv("BSC wallet 2", CryptoMovement.Kind.WITHDRAWAL, may8, "BNB", "2");
    presale.setChainTx("0x3101");
    presale.setCounterparty(PAIR);
    // an exchange's withdrawal (no chain transaction) still pairs by its units
    CryptoMovement fromExchange = mv("BINANCE", CryptoMovement.Kind.WITHDRAWAL, may8, "BNB", "1.5");
    CryptoMovement arrived = mv("BSC main", CryptoMovement.Kind.DEPOSIT, may8, "BNB", "1.4995");
    arrived.setChainTx("0x9999");
    List<CryptoMovement> m = List.of(fromExchange, in, presale, arrived);
    Map<CryptoMovement, CryptoMovement> t = CryptoPortfolio.transfers(m);
    assertNull(t.get(in), "a third party's BNB is not the other wallet's presale payment");
    assertTrue(t.get(arrived) == fromExchange);
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = Map.of("BNB", new TreeMap<>(Map.of(may8, new BigDecimal("500"))));
    Map<String, CryptoPortfolio.Account> accounts = new java.util.HashMap<>();
    CryptoPortfolio.accounts(m, prices, may8).forEach(a -> accounts.put(a.source(), a));
    // main: 2.033 BNB at 500 from outside, wallet 2: 2 BNB at 500 to outside
    assertEquals(0, new BigDecimal("1016.72").compareTo(accounts.get("BSC main").inOutside()), accounts.toString());
    assertEquals(0, new BigDecimal("1000.00").compareTo(accounts.get("BSC wallet 2").outOutside()), accounts.toString());
    assertEquals(0, accounts.get("BSC wallet 2").outToOwn().signum());
  }

  @Test
  void aSwapInTheWalletRealisesItsGainAndCarriesTheValue() {
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    List<CryptoWalletTransfer> rows = List.of(
        t("0x01", null, "IN", E18, EXCHANGE, D1),
        t("0x02", null, "OUT", E18.divide(BigInteger.TWO), PAIR, D1), t("0x02", MEME, "IN", BigInteger.valueOf(1000), PAIR, D1),
        t("0x03", MEME, "OUT", BigInteger.valueOf(1000), PAIR, D2), t("0x03", null, "IN", E18.multiply(BigInteger.TWO), PAIR, D2));
    CryptoWalletToken meme = token(MEME, "MEME", CryptoWalletToken.Verdict.UNPRICED);
    List<CryptoMovement> m = new ArrayList<>(WalletHistory.movements(w, rows, null, Map.of(MEME, meme), Map.of(MEME, "MEME")));
    assertEquals(List.of("DEPOSIT BNB", "SELL BNB", "BUY MEME", "SELL MEME", "BUY BNB"),
        m.stream().map(x -> x.getKind() + " " + x.getAsset()).toList());
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = new java.util.HashMap<>(bnb());
    prices.put("MEME", WalletPrices.series(null, new TreeMap<>(Map.of(D1, new BigDecimal("0.15"), D2, new BigDecimal("0.8"))),
        LocalDate.of(2026, 12, 3), false));
    WalletPrices.valueSwaps(m, new CryptoPortfolio.Pricer(m, prices), "BSC ");
    CryptoPortfolio.Totals totals = CryptoPortfolio.totals(m, prices, CryptoPortfolio.holdings(m, prices, D2), D2);
    // BNB: half sold at cost (0), then MEME bought for 150 and sold for 800: 650 realised
    assertEquals(0, new BigDecimal("650.00").compareTo(totals.realised()), totals.toString());
    // in BNB now: 0.5 + 2 = 2.5 BNB at 400
    assertEquals(0, new BigDecimal("1000.00").compareTo(totals.value()));
    List<CryptoPortfolio.Account> accounts = CryptoPortfolio.accounts(m, prices, D2);
    CryptoPortfolio.Account a = accounts.getFirst();
    assertEquals("BSC main", a.source());
    assertEquals(0, new BigDecimal("300.00").compareTo(a.inOutside()), a.toString());
    assertEquals(0, new BigDecimal("650.00").compareTo(a.realised()));
    assertEquals("ALL", accounts.getLast().source());
    assertNull(new IdentityHashMap<>().get(a));
  }

  private static final String BUSD = "0x00000000000000000000000000000000000000d1";
  private static final String USDT = "0x00000000000000000000000000000000000000d2";
  private static final String ROUTER = "0x00000000000000000000000000000000000000f1";
  private static final LocalDate MAY_12 = LocalDate.of(2021, 5, 12);
  private static final LocalDate NOV_17 = LocalDate.of(2021, 11, 17);

  /**
   * One stablecoin swapped for BNB through a router (made-up amounts): the stablecoin goes to the pair, the BNB comes
   * back from the router. 12/05/2021: 23,800 BUSD for 37.6 BNB, the BUSD already in the wallet; 17/11/2021: 4,500 USDT
   * in from an exchange (money from outside), then swapped for 7.8 BNB.
   */
  private static List<CryptoWalletTransfer> quoteSwaps() {
    BigInteger e18 = E18;
    return List.of(
        t("0x10", BUSD, "IN", BigInteger.valueOf(23800).multiply(e18), OTHER_WALLET, MAY_12),
        t("0x11", BUSD, "OUT", BigInteger.valueOf(23800).multiply(e18), PAIR, MAY_12),
        t("0x11", null, "IN", BigInteger.valueOf(376).multiply(e18).divide(BigInteger.TEN), ROUTER, MAY_12),
        t("0x12", USDT, "IN", BigInteger.valueOf(4500).multiply(e18), EXCHANGE, NOV_17),
        t("0x13", USDT, "OUT", BigInteger.valueOf(4500).multiply(e18), PAIR, NOV_17),
        t("0x13", null, "OUT", BigInteger.ZERO, ROUTER, NOV_17),
        t("0x13", null, "IN", BigInteger.valueOf(78).multiply(e18).divide(BigInteger.TEN), ROUTER, NOV_17));
  }

  private static Map<String, NavigableMap<LocalDate, BigDecimal>> quotePrices() {
    return Map.of(
        "BNB", new TreeMap<>(Map.of(MAY_12, new BigDecimal("520"), NOV_17, new BigDecimal("510"))),
        "USDT", new TreeMap<>(Map.of(MAY_12, new BigDecimal("0.82"), NOV_17, new BigDecimal("0.88"))),
        "BUSD", new TreeMap<>(Map.of(MAY_12, new BigDecimal("0.82"), NOV_17, new BigDecimal("0.88"))));
  }

  @Test
  void aStablecoinSwappedForBnbIsNeitherMoneyInNorMoneyOut() {
    TokenPerformance.Result r = TokenPerformance.compute(quoteSwaps(), Map.of(), Map.of(BUSD, "BUSD", USDT, "USDT"),
        Set.of(WALLET, OTHER_WALLET), quotePrices(), Map.of(), Map.of());
    // only the USDT from the exchange came from outside: 4,500 at 0.88
    assertEquals(0, new BigDecimal("3960.00").compareTo(r.flows().inEur()), r.flows().toString());
    assertEquals(0, r.flows().outEur().signum(), r.flows().toString());
    assertEquals(1, r.flows().deposits());
    assertEquals(0, r.flows().withdrawals());
  }

  @Test
  void theAccountsOfTheWalletsCountAStablecoinSwapAsATradeToo() {
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    CryptoWalletToken busd = token(BUSD, "BUSD", CryptoWalletToken.Verdict.VALUED);
    busd.setDecimals(18);
    CryptoWalletToken usdt = token(USDT, "USDT", CryptoWalletToken.Verdict.VALUED);
    usdt.setDecimals(18);
    List<CryptoMovement> m = new ArrayList<>(WalletHistory.movements(w, quoteSwaps(), null,
        Map.of(BUSD, busd, USDT, usdt), Map.of(BUSD, "BUSD", USDT, "USDT")));
    assertEquals(List.of("DEPOSIT BUSD", "SELL BUSD", "BUY BNB", "DEPOSIT USDT", "SELL USDT", "BUY BNB"),
        m.stream().map(x -> x.getKind() + " " + x.getAsset()).toList());
  }
}
