package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The balances of a BSC address from recorded JSON-RPC answers: hex quantities, 32-byte words of eth_call, decimals,
 * errors of the node. No node is called. Made-up addresses.
 */
public class BscBalancesTests {

  public static final String WALLET = "0x0000000000000000000000000000000000000001";
  static final String TOKEN_18 = "0x00000000000000000000000000000000000000a1";
  static final String TOKEN_6 = "0x00000000000000000000000000000000000000a2";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  static String answer(String result) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"" + result + "\"}";
  }

  static String word(String hex) {
    return "0x" + "0".repeat(64 - hex.length()) + hex;
  }

  /**
   * A node that knows one address: 2 BNB; 1234.5 of an 18-decimals token; 2.5 of a 6-decimals token. Every request
   * seen is kept.
   */
  public static final class RecordedNode implements JsonRpcTransport {
    final List<String> seen = new ArrayList<>();
    final Map<String, String> balances;
    final Map<String, String> decimals;
    final String bnb;

    public RecordedNode(String bnb, Map<String, String> balances, Map<String, String> decimals) {
      this.bnb = bnb;
      this.balances = balances;
      this.decimals = decimals;
    }

    @Override
    public String post(String url, String body) {
      seen.add(body);
      JsonNode request = JSON.readTree(body);
      JsonNode params = request.get("params");
      if (request.get("method").asString().equals("eth_getBalance")) {
        return answer(bnb);
      }
      String to = params.get(0).get("to").asString();
      String data = params.get(0).get("data").asString();
      if (data.equals("0x313ce567") && decimals.containsKey(to)) {
        return answer(word(decimals.get(to)));
      }
      if (data.startsWith("0x70a08231") && data.endsWith(WALLET.substring(2)) && balances.containsKey(to)) {
        return answer(word(balances.get(to)));
      }
      return "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32000,\"message\":\"execution reverted\"}}";
    }
  }

  static RecordedNode node() {
    return new RecordedNode("0x1bc16d674ec80000", Map.of(TOKEN_18, "42ec210956b3ba0000", TOKEN_6, "2625a0"),
        Map.of(TOKEN_18, "12", TOKEN_6, "6"));
  }

  @Test
  void hexQuantitiesAndWords() throws Exception {
    assertEquals(BigInteger.ZERO, BscBalances.quantity(answer("0x0")));
    assertEquals(new BigInteger("2000000000000000000"), BscBalances.quantity(answer("0x1bc16d674ec80000")));
    assertEquals(new BigInteger("1234500000000000000000"), BscBalances.quantity(answer(word("42ec210956b3ba0000"))));
    assertEquals(18, BscBalances.decimals(BscBalances.quantity(answer(word("12")))));
    assertEquals(0, new BigDecimal("2").compareTo(BscBalances.units(new BigInteger("2000000000000000000"), 18)));
    assertEquals(new BigDecimal("2.5"), BscBalances.units(BigInteger.valueOf(2_500_000), 6));
    assertEquals(new BigDecimal("0.000000000000000001"), BscBalances.units(BigInteger.ONE, 18));
    assertEquals(new BigDecimal("0"), BscBalances.units(BigInteger.ZERO, 18));
    // more than 18 decimals: cut to what the table keeps
    assertEquals(new BigDecimal("0.000000000000000001"), BscBalances.units(BigInteger.valueOf(15), 19));
  }

  @Test
  void whatIsNotABalance() {
    // an eth_call to an address without a contract answers "0x"
    assertEquals("BAD_DATA", assertThrows(BscBalances.RpcException.class,
        () -> BscBalances.quantity(answer("0x"))).code);
    assertEquals("BAD_DATA", assertThrows(BscBalances.RpcException.class,
        () -> BscBalances.quantity(answer("12"))).code);
    assertEquals("BAD_DATA", assertThrows(BscBalances.RpcException.class,
        () -> BscBalances.quantity("<html>rate limited</html>")).code);
    assertEquals("RPC_ERROR", assertThrows(BscBalances.RpcException.class,
        () -> BscBalances.quantity("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32005,\"message\":\"limit\"}}")).code);
    assertEquals("BAD_DATA", assertThrows(BscBalances.RpcException.class,
        () -> BscBalances.decimals(BigInteger.valueOf(77))).code);
  }

  @Test
  void theRequests() {
    assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_getBalance\",\"params\":[\"" + WALLET
        + "\",\"latest\"]}", BscBalances.getBalance(WALLET));
    String data = BscBalances.balanceOf(WALLET);
    assertEquals(2 + 8 + 64, data.length());
    assertEquals("0x70a08231000000000000000000000000" + WALLET.substring(2), data);
  }

  @Test
  void aWalletReadWithTheDecimalsOfEachTokenOnce() throws IOException {
    RecordedNode node = node();
    BscBalances bsc = new BscBalances(node, "http://node.invalid", "AAA=" + TOKEN_18 + ", bbb=" + TOKEN_6.toUpperCase()
        .replace("0X", "0x"));
    assertEquals(List.of(new BscBalances.Token("AAA", TOKEN_18), new BscBalances.Token("BBB", TOKEN_6)), bsc.tokens());
    Map<String, BigDecimal> units = bsc.read(WALLET);
    assertEquals(List.of("BNB", "AAA", "BBB"), List.copyOf(units.keySet()));
    assertEquals(0, new BigDecimal("2").compareTo(units.get("BNB")));
    assertEquals(0, new BigDecimal("1234.5").compareTo(units.get("AAA")));
    assertEquals(0, new BigDecimal("2.5").compareTo(units.get("BBB")));
    assertEquals(5, node.seen.size());
    bsc.read(WALLET);
    // the second time without the decimals
    assertEquals(8, node.seen.size());
    assertTrue(node.seen.stream().noneMatch(b -> b.contains("0X")));
  }

  @Test
  void aNodeErrorFailsTheWholeReading() {
    BscBalances bsc = new BscBalances(node(), "http://node.invalid", "AAA=" + TOKEN_18 + ",CCC=0x" + "b".repeat(40));
    assertThrows(BscBalances.RpcException.class, () -> bsc.read(WALLET));
  }

  @Test
  void theTokenList() {
    List<BscBalances.Token> tokens = BscBalances.parseTokens(BscBalances.DEFAULT_TOKENS);
    assertEquals(List.of("USDT", "USDC", "BUSD", "WBNB", "ETH", "BTCB", "CAKE"),
        tokens.stream().map(BscBalances.Token::symbol).toList());
    // every one priced
    tokens.forEach(t -> assertTrue(CryptoPrices.IDS.containsKey(t.symbol()), t.symbol()));
    assertTrue(CryptoPrices.IDS.containsKey(BscBalances.NATIVE));
    assertThrows(IllegalArgumentException.class, () -> BscBalances.parseTokens("USDT=0x123"));
    assertThrows(IllegalArgumentException.class, () -> BscBalances.parseTokens("BNB=0x" + "a".repeat(40)));
  }

  @Test
  void theTextAContractGivesAsAStringOrABytes32() {
    // "Tether USD" as an ABI string: offset 32, length 10, the bytes
    String abi = "0x" + "0".repeat(62) + "20" + "0".repeat(62) + "0a" + "5465746865722055534400" + "0".repeat(42);
    assertEquals("Tether USD", BscBalances.text(abi));
    // "MKR" as a bytes32 padded with zeros
    assertEquals("MKR", BscBalances.text("0x4d4b52" + "0".repeat(58)));
    assertEquals(null, BscBalances.text("0x"));
    assertEquals(null, BscBalances.result("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32000,\"message\":\"execution reverted\"}}"));
  }

  @Test
  void whatKindOfContract() {
    CryptoAddress pair = new CryptoAddress();
    pair.setToken0("0x" + "1".repeat(40));
    pair.setToken1("0x" + "2".repeat(40));
    assertEquals(CryptoAddress.Kind.LP, CryptoAddresses.kind(pair, null, null));
    CryptoAddress router = new CryptoAddress();
    assertEquals(CryptoAddress.Kind.ROUTER, CryptoAddresses.kind(router, "0x" + "3".repeat(40), "0x" + "4".repeat(40)));
    CryptoAddress token = new CryptoAddress();
    token.setSymbol("CAKE");
    assertEquals(CryptoAddress.Kind.TOKEN, CryptoAddresses.kind(token, null, null));
    assertEquals(CryptoAddress.Kind.CONTRACT, CryptoAddresses.kind(new CryptoAddress(), null, null));
  }

  @Test
  void aRouterOnlyPassesASwapOnAndHoldsNoPosition() {
    CryptoAddress router = new CryptoAddress();
    router.setContract(true);
    router.setKind(CryptoAddress.Kind.ROUTER);
    assertFalse(CryptoAddresses.holdsMoney(router));
    CryptoAddress staking = new CryptoAddress();
    staking.setContract(true);
    staking.setKind(CryptoAddress.Kind.CONTRACT);
    assertTrue(CryptoAddresses.holdsMoney(staking));
    CryptoAddress wallet = new CryptoAddress();
    wallet.setKind(CryptoAddress.Kind.WALLET);
    assertFalse(CryptoAddresses.holdsMoney(wallet));
    router.setAddress("0x" + "1".repeat(40));
    staking.setAddress("0x" + "2".repeat(40));
    wallet.setAddress("0x" + "3".repeat(40));
    // the contracts the wallets' DeFi positions are looked for among
    assertEquals(java.util.Set.of(staking.getAddress()), CryptoAddresses.holdingMoney(List.of(router, staking, wallet)));
  }
}
