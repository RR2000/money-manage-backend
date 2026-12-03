package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Money put into a contract and got back: made-up wallets, contracts and prices. */
class DefiPositionsTests {

  private static final String WALLET = "0x00000000000000000000000000000000000000aa";
  private static final String OTHER_WALLET = "0x00000000000000000000000000000000000000ab";
  private static final String EXCHANGE = "0x00000000000000000000000000000000000000ee";
  private static final String STAKING = "0x00000000000000000000000000000000000000f1";
  private static final String SALE = "0x00000000000000000000000000000000000000f2";
  private static final String PAIR = "0x00000000000000000000000000000000000000bb";
  private static final String POOL = "0x00000000000000000000000000000000000000bc";
  private static final String USDT = "0x55d398326f99059ff775485246999027b3197955";
  private static final String MEME = "0x00000000000000000000000000000000000000c1";
  private static final BigInteger E18 = BigInteger.TEN.pow(18);
  private static final LocalDate D1 = LocalDate.of(2021, 11, 1);
  private static final LocalDate D2 = LocalDate.of(2021, 11, 10);
  private static final LocalDate D3 = LocalDate.of(2021, 11, 17);
  private static final LocalDate D4 = LocalDate.of(2021, 12, 1);

  private static int n;

  private static CryptoWalletTransfer t(String hash, String contract, String dir, BigInteger raw, String counterparty,
                                        LocalDate day) {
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

  private static BigInteger usdt(long units) {
    return BigInteger.valueOf(units).multiply(E18);
  }

  /** USDT 4500 in from an exchange; 4500 into a sale, refunded 4512; 1 BNB into staking, still there; a swap */
  private static List<CryptoWalletTransfer> rows() {
    return new ArrayList<>(List.of(
        t("0x01", USDT, "IN", usdt(4500), EXCHANGE, D1),
        t("0x02", USDT, "OUT", usdt(4500), SALE, D2),
        t("0x03", USDT, "IN", usdt(4512), SALE, D3),
        t("0x04", null, "IN", E18, EXCHANGE, D1),
        t("0x05", null, "OUT", E18.divide(BigInteger.TWO), STAKING, D2),
        // a swap through a pair (a contract): not a position
        t("0x06", null, "OUT", E18.divide(BigInteger.TEN), PAIR, D2), t("0x06", MEME, "IN", BigInteger.TEN, PAIR, D2),
        // to the other wallet: not a position
        t("0x07", null, "OUT", E18.divide(BigInteger.TEN), OTHER_WALLET, D4),
        // liquidity added: BNB into a pool, its LP token minted for the wallet: a position
        t("0x08", null, "OUT", E18.divide(BigInteger.TEN), POOL, D4),
        t("0x08", POOL, "IN", BigInteger.TEN, DefiPositions.MINT, D4)));
  }

  private static final Set<String> CONTRACTS = Set.of(STAKING, SALE, PAIR, POOL, USDT);
  private static final Set<String> OWN = Set.of(WALLET, OTHER_WALLET);

  @Test
  void onlySendsToAContractOutsideASwapOpenAPosition() {
    Set<String> positions = DefiPositions.counterparties(rows(), CONTRACTS, OWN,
        c -> c == null || c.equals(USDT));
    assertEquals(Set.of(SALE, STAKING, POOL), positions);
    // a contract that only ever sent something (an airdrop, a claim) is no position
    assertEquals(Set.of(), DefiPositions.counterparties(List.of(t("0x09", USDT, "IN", usdt(5), SALE, D1)),
        CONTRACTS, OWN, c -> true));
  }

  private static Map<String, NavigableMap<LocalDate, BigDecimal>> prices() {
    Map<String, NavigableMap<LocalDate, BigDecimal>> p = new HashMap<>();
    p.put("BNB", new TreeMap<>(Map.of(D1, new BigDecimal("500"), D2, new BigDecimal("500"), D3, new BigDecimal("500"),
        D4, new BigDecimal("500"))));
    p.put("USDT", new TreeMap<>(Map.of(D1, new BigDecimal("0.90"), D2, new BigDecimal("0.90"), D3, new BigDecimal("0.90"),
        D4, new BigDecimal("0.90"))));
    return p;
  }

  @Test
  void aRefundClosesItsPositionAndIsNotMoneyFromOutside() {
    CryptoWallet w = new CryptoWallet();
    w.setId(1L);
    w.setChain("BSC");
    w.setLabel("main");
    CryptoWalletToken usdt = new CryptoWalletToken();
    usdt.setId(new CryptoWalletToken.Key("BSC", USDT));
    usdt.setSymbol("USDT");
    usdt.setVerdict(CryptoWalletToken.Verdict.VALUED);
    usdt.setDecimals(18);
    List<CryptoWalletTransfer> rows = rows().stream().filter(x -> x.getContract() == null || x.getContract().equals(USDT))
        .toList();
    List<CryptoMovement> m = new ArrayList<>(WalletHistory.movements(w, rows, null, Map.of(USDT, usdt), Map.of(USDT, "USDT")));
    DefiPositions.mark(m, Set.of(SALE, STAKING, POOL));
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = prices();

    CryptoPortfolio.Account a = CryptoPortfolio.accounts(m, prices, D4).getFirst();
    // in from outside: 4500 USDT (4050) and 1 BNB (500); the refund is not
    assertEquals(0, new BigDecimal("4550.00").compareTo(a.inOutside()), a.toString());
    // out to outside: the 0.1 BNB of the swap for a token not counted and the 0.1 BNB to a wallet not followed here
    // (100), never the sale nor the staking
    assertEquals(0, new BigDecimal("100.00").compareTo(a.outOutside()), a.toString());
    // into positions: 4500 USDT at cost 4050, half a BNB at cost 250, 0.1 BNB into the pool at 50; back: 4512 USDT =
    // 4060.80; the sale made 10.80
    assertEquals(0, new BigDecimal("4350.00").compareTo(a.defiOut()), a.toString());
    assertEquals(0, new BigDecimal("4060.80").compareTo(a.defiIn()), a.toString());
    assertEquals(0, new BigDecimal("10.80").compareTo(a.defiRealised()), a.toString());

    List<DefiPositions.Position> positions = CryptoPortfolio.positions(m, prices, D4);
    DefiPositions.Position sale = positions.stream().filter(p -> p.contract().equals(SALE)).findFirst().orElseThrow();
    assertEquals(DefiPositions.State.CLOSED, sale.state());
    assertEquals(0, new BigDecimal("10.80").compareTo(sale.realised()));
    DefiPositions.Position staking = positions.stream().filter(p -> p.contract().equals(STAKING)).findFirst().orElseThrow();
    assertEquals(DefiPositions.State.OPEN, staking.state());
    assertEquals(0, new BigDecimal("250.00").compareTo(staking.cost()));
    assertNull(staking.realised());
  }

  @Test
  void theMoneyInAndOutOfTheWalletsLeavesThePositionsOut() {
    CryptoWalletToken usdt = new CryptoWalletToken();
    usdt.setId(new CryptoWalletToken.Key("BSC", USDT));
    usdt.setSymbol("USDT");
    usdt.setVerdict(CryptoWalletToken.Verdict.VALUED);
    usdt.setDecimals(18);
    Map<String, NavigableMap<LocalDate, BigDecimal>> prices = prices();
    TokenPerformance.Result without = TokenPerformance.compute(rows(), Map.of(USDT, usdt), Map.of(USDT, "USDT"), OWN,
        prices, Map.of(), Map.of());
    TokenPerformance.Result with = TokenPerformance.compute(rows(), Map.of(USDT, usdt), Map.of(USDT, "USDT"), OWN,
        prices, Map.of(), Map.of(), Set.of(SALE, STAKING));
    // before: the refund counted as money in (4512 USDT) and the sends as money out
    assertEquals(3, without.flows().deposits());
    // now only the exchange: 4500 USDT and 1 BNB in, nothing out
    assertEquals(2, with.flows().deposits(), with.flows().toString());
    assertEquals(0, with.flows().withdrawals(), with.flows().toString());
    assertEquals(0, new BigDecimal("4550.00").compareTo(with.flows().inEur()), with.flows().toString());
  }
}
