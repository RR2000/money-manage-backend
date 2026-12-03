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
}
