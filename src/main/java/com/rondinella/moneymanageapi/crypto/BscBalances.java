package com.rondinella.moneymanageapi.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Today's balances of a BSC address from a public JSON-RPC node, without a key: BNB with {@code eth_getBalance}, and
 * every BEP-20 token of a configured list ({@code app.crypto.wallets.bsc.tokens}, {@code SYMBOL=contract,...}) with
 * {@code eth_call balanceOf(address)}; the decimals of a token with {@code eth_call decimals()}, once per run of the
 * server. Quantities are hex; units = raw / 10^decimals.
 */
@Component
public class BscBalances {

  public static final String CHAIN = "BSC";
  public static final String NATIVE = "BNB";
  public static final int NATIVE_DECIMALS = 18;
  public static final String DEFAULT_RPC = "https://bsc-dataseed.bnbchain.org";
  /** the common BEP-20 tokens: Binance-Peg USDT (BSC-USD), USDC, BUSD, wrapped BNB, Binance-Peg ETH, BTCB, CAKE */
  public static final String DEFAULT_TOKENS = String.join(",",
      "USDT=0x55d398326f99059ff775485246999027b3197955",
      "USDC=0x8ac76a51cc950d9822d68b83fe1ad97b32cd580d",
      "BUSD=0xe9e7cea3dedca5984780bafc599bd69add087d56",
      "WBNB=0xbb4cdb9cbd36b01bd1cbaebf2de08d9173bc095c",
      "ETH=0x2170ed0880ac9a755fd29b2688956bd959f933f8",
      "BTCB=0x7130d2a12b9bcbfae4f2634d864a1ee1ce3ead9c",
      "CAKE=0x0e09fabb73bd3ade0a17ecc321fd13a19e81ce82");

  static final Pattern ADDRESS = Pattern.compile("^0x[0-9a-f]{40}$");
  private static final Pattern SYMBOL = Pattern.compile("^[A-Z0-9]{1,20}$");
  private static final Pattern HEX = Pattern.compile("^0x[0-9a-fA-F]{1,64}$");
  private static final String BALANCE_OF = "0x70a08231";
  private static final String DECIMALS = "0x313ce567";
  /** what DECIMAL(38, 18) holds */
  private static final BigDecimal MAX_UNITS = BigDecimal.TEN.pow(20);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record Token(String symbol, String contract) {
  }

  /** the node answered with an error ({@code RPC_ERROR}), or with something that is not a quantity ({@code BAD_DATA}) */
  static final class RpcException extends IOException {
    final String code;

    RpcException(String code, String message) {
      super(message);
      this.code = code;
    }
  }

  private final JsonRpcTransport transport;
  private final String url;
  private final List<Token> tokens;
  private final Map<String, Integer> decimals = new ConcurrentHashMap<>();

  public BscBalances(JsonRpcTransport transport,
                     @Value("${app.crypto.wallets.bsc.rpc-url:" + DEFAULT_RPC + "}") String url,
                     @Value("${app.crypto.wallets.bsc.tokens:}") String tokens) {
    this.transport = transport;
    this.url = url;
    this.tokens = parseTokens(tokens == null || tokens.isBlank() ? DEFAULT_TOKENS : tokens);
  }

  public List<Token> tokens() {
    return tokens;
  }

  /** the assets of the list: BNB first, then the tokens (zero included); all or an exception */
  public Map<String, BigDecimal> read(String address) throws IOException {
    return read(address, List.of());
  }

  /** the assets of the list and the {@code extra} tokens (the ones the user counts, see WalletHistory) */
  public Map<String, BigDecimal> read(String address, List<Token> extra) throws IOException {
    if (!ADDRESS.matcher(address).matches()) {
      throw new IllegalArgumentException("address");
    }
    Map<String, BigDecimal> out = new LinkedHashMap<>();
    out.put(NATIVE, units(quantity(transport.post(url, getBalance(address))), NATIVE_DECIMALS));
    List<Token> all = new ArrayList<>(tokens);
    all.addAll(extra);
    for (Token t : all) {
      out.merge(t.symbol(), units(quantity(transport.post(url, call(t.contract(), balanceOf(address)))),
          decimalsOf(t.contract())), BigDecimal::add);
    }
    return out;
  }

  /** the decimals of a token contract (a read of the contract, once per run of the server) */
  public int decimalsOf(String contract) throws IOException {
    Integer d = decimals.get(contract);
    if (d == null) {
      d = decimals(quantity(transport.post(url, call(contract, DECIMALS))));
      decimals.put(contract, d);
    }
    return d;
  }

  /** whether an address has code: a contract (true) or a plain wallet (false) */
  public boolean hasCode(String address) throws IOException {
    if (!ADDRESS.matcher(address).matches()) {
      throw new IllegalArgumentException("address");
    }
    String hex = result(transport.post(url, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_getCode\",\"params\":[\""
        + address + "\",\"latest\"]}"));
    if (hex == null) {
      throw new RpcException("BAD_DATA", "no code result");
    }
    return hex.length() > 2 && !hex.matches("^0x0*$");
  }

  /** a text the contract gives with a call without arguments (name(), symbol()): an ABI string or a bytes32; null if none */
  public String callText(String contract, String selector) {
    try {
      return text(result(transport.post(url, call(contract, selector))));
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /** an address the contract gives with a call without arguments (token0(), factory()); null if none */
  public String callAddress(String contract, String selector) {
    try {
      String hex = result(transport.post(url, call(contract, selector)));
      if (hex == null || hex.length() != 66) {
        return null;
      }
      String a = "0x" + hex.substring(26).toLowerCase(Locale.ROOT);
      return a.matches("^0x0{40}$") ? null : a;
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /** the {@code result} of an answer as it is, null on an error (a call that reverts) */
  static String result(String body) {
    JsonNode node;
    try {
      node = JSON.readTree(body);
    } catch (RuntimeException e) {
      return null;
    }
    JsonNode error = node == null ? null : node.get("error");
    JsonNode result = node == null ? null : node.get("result");
    return (error != null && !error.isNull()) || result == null || !result.isString() ? null : result.asString();
  }

  /** an ABI-encoded string (offset, length, bytes) or a bytes32 padded with zeros, as printable text; null if neither */
  static String text(String hex) {
    if (hex == null || !hex.startsWith("0x") || hex.length() < 66) {
      return null;
    }
    String body = hex.substring(2);
    byte[] bytes;
    try {
      if (body.length() >= 128 && new BigInteger(body.substring(0, 64), 16).intValue() == 32) {
        int length = new BigInteger(body.substring(64, 128), 16).intValue();
        if (length < 0 || length > 200 || 128 + length * 2 > body.length()) {
          return null;
        }
        bytes = java.util.HexFormat.of().parseHex(body.substring(128, 128 + length * 2));
      } else {
        String word = body.substring(0, 64).replaceAll("(00)+$", "");
        if (word.length() % 2 != 0) {
          word = word + "0";
        }
        bytes = java.util.HexFormat.of().parseHex(word);
      }
    } catch (RuntimeException e) {
      return null;
    }
    String t = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).replaceAll("[\\p{Cntrl}\\uFFFD]", "").strip();
    return t.isEmpty() ? null : t.length() > 100 ? t.substring(0, 100) : t;
  }

  // ---- requests and answers, without the network

  static String getBalance(String address) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_getBalance\",\"params\":[\"" + address + "\",\"latest\"]}";
  }

  static String call(String to, String data) {
    return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_call\",\"params\":[{\"to\":\"" + to + "\",\"data\":\""
        + data + "\"},\"latest\"]}";
  }

  /** balanceOf(address): the selector, then the address left-padded to 32 bytes */
  static String balanceOf(String address) {
    return BALANCE_OF + "0".repeat(24) + address.substring(2);
  }

  /** the {@code result} of an answer as a number: "0x0", "0x1bc16d674ec80000", or the 32-byte word of an eth_call */
  static BigInteger quantity(String body) throws RpcException {
    JsonNode node;
    try {
      node = JSON.readTree(body);
    } catch (RuntimeException e) {
      throw new RpcException("BAD_DATA", "not JSON");
    }
    JsonNode error = node == null ? null : node.get("error");
    if (error != null && !error.isNull()) {
      throw new RpcException("RPC_ERROR", "node error");
    }
    JsonNode result = node == null ? null : node.get("result");
    if (result == null || !result.isString()) {
      throw new RpcException("BAD_DATA", "no result");
    }
    // "0x" alone is an eth_call to an address without a contract: not a balance
    String hex = result.asString();
    if (!HEX.matcher(hex).matches()) {
      throw new RpcException("BAD_DATA", "not a quantity");
    }
    return new BigInteger(hex.substring(2), 16);
  }

  static int decimals(BigInteger raw) throws RpcException {
    if (raw.compareTo(BigInteger.valueOf(36)) > 0) {
      throw new RpcException("BAD_DATA", "decimals");
    }
    return raw.intValue();
  }

  /** raw / 10^decimals, at most 18 decimals (what the table keeps) */
  static BigDecimal units(BigInteger raw, int decimals) throws RpcException {
    BigDecimal u = new BigDecimal(raw, decimals);
    if (u.scale() > 18) {
      u = u.setScale(18, RoundingMode.DOWN);
    }
    if (u.compareTo(MAX_UNITS) >= 0) {
      throw new RpcException("BAD_DATA", "too many units");
    }
    u = u.stripTrailingZeros();
    return u.scale() < 0 ? u.setScale(0) : u;
  }

  /** "SYMBOL=0xcontract,..." */
  static List<Token> parseTokens(String spec) {
    List<Token> out = new ArrayList<>();
    for (String part : spec.split(",")) {
      String p = part.strip();
      if (p.isEmpty()) {
        continue;
      }
      String[] kv = p.split("=", 2);
      String symbol = kv[0].strip().toUpperCase(Locale.ROOT);
      String contract = kv.length < 2 ? "" : kv[1].strip().toLowerCase(Locale.ROOT);
      if (!SYMBOL.matcher(symbol).matches() || !ADDRESS.matcher(contract).matches() || NATIVE.equals(symbol)) {
        throw new IllegalArgumentException("app.crypto.wallets.bsc.tokens: bad entry " + p);
      }
      out.add(new Token(symbol, contract));
    }
    return List.copyOf(out);
  }
}
