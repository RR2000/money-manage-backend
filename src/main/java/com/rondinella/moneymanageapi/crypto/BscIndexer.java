package com.rondinella.moneymanageapi.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The transfers of a BSC address from NodeReal ({@code nr_getAssetTransfers}, its free plan): BNB moved by the
 * transactions themselves (external) and by contracts (internal: the BNB a DEX swap pays out), and BEP-20 tokens, in
 * and out, in block windows below the indexer's limit (2,000,000), page
 * by page. Read only, by the server, with the key of {@code MONEY_NODEREAL_API_KEY}; no key: not configured. The key
 * is part of the URL and is never logged.
 */
@Component
public class BscIndexer {

  public static final String DEFAULT_URL = "https://bsc-mainnet.nodereal.io/v1/";
  /** the widest window the indexer accepts is below 2,000,000 blocks */
  public static final long WINDOW = 1_999_999;
  static final int PAGE = 1000;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** the node said no (rate limit, bad range...) or answered something else */
  public static final class IndexerException extends IOException {
    public final String code;

    IndexerException(String code) {
      super(code);
      this.code = code;
    }
  }

  /**
   * one page of transfers, the key of the next one (null: the last), and the symbol and name the indexer gives each
   * token contract of the page (contract -> {symbol, name})
   */
  public record Page(List<CryptoWalletTransfer> transfers, String pageKey, Map<String, String[]> names) {
  }

  private final JsonRpcTransport transport;
  private final String url;
  private final boolean configured;

  public BscIndexer(JsonRpcTransport transport,
                    @Value("${app.crypto.wallets.history.nodereal-url:" + DEFAULT_URL + "}") String base,
                    @Value("${app.crypto.wallets.history.nodereal-key:}") String key) {
    this.transport = transport;
    this.configured = key != null && !key.isBlank();
    this.url = configured ? base + key.strip() : null;
  }

  public boolean configured() {
    return configured;
  }

  /** the last block */
  public long head() throws IOException {
    JsonNode r = result(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_blockNumber\",\"params\":[]}"));
    return parseHex(r.asString()).longValue();
  }

  /**
   * the raw balance of {@code address} at the end of {@code block}: of a BEP-20 token ({@code contract}) with a read of
   * {@code balanceOf}, or of BNB ({@code contract} null); the indexer's node keeps the old blocks (archive), its free
   * plan included (checked 03/12)
   */
  public BigInteger balanceAt(String contract, String address, long block) throws IOException {
    String tag = "\"0x" + Long.toHexString(block) + "\"";
    String body = contract == null
        ? "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_getBalance\",\"params\":[\"" + address + "\"," + tag + "]}"
        : "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_call\",\"params\":[{\"to\":\"" + contract + "\",\"data\":\""
          + BscBalances.balanceOf(address) + "\"}," + tag + "]}";
    JsonNode r = result(post(body));
    String hex = r.asString();
    if (hex == null || !hex.matches("^0x[0-9a-fA-F]{1,64}$")) {
      throw new IndexerException("BAD_DATA");
    }
    return new BigInteger(hex.substring(2), 16);
  }

  /** a page of the transfers of {@code address} in {@code from..to} (both included), out or in */
  public Page page(String address, long from, long to, boolean out, String pageKey) throws IOException {
    String params = "{\"category\":[\"external\",\"internal\",\"20\"],\"fromBlock\":\"0x" + Long.toHexString(from)
        + "\",\"toBlock\":\"0x" + Long.toHexString(to) + "\",\"" + (out ? "fromAddress" : "toAddress") + "\":\""
        + address + "\",\"order\":\"asc\",\"maxCount\":\"0x" + Integer.toHexString(PAGE) + "\""
        + (pageKey == null ? "" : ",\"pageKey\":\"" + pageKey.replaceAll("[^A-Za-z0-9_\\-]", "") + "\"") + "}";
    JsonNode r = result(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"nr_getAssetTransfers\",\"params\":[" + params + "]}"));
    return parse(r, address, out);
  }

  private String post(String body) throws IOException {
    if (!configured) {
      throw new IndexerException("NOT_CONFIGURED");
    }
    try {
      return transport.post(url, body);
    } catch (IndexerException e) {
      throw e;
    } catch (IOException e) {
      // the message may carry the status, never the URL
      throw new IndexerException(e.getMessage() != null && e.getMessage().startsWith("HTTP_") ? e.getMessage() : "UNREACHABLE");
    }
  }

  static JsonNode result(String body) throws IndexerException {
    JsonNode node;
    try {
      node = JSON.readTree(body);
    } catch (RuntimeException e) {
      throw new IndexerException("BAD_DATA");
    }
    JsonNode error = node == null ? null : node.get("error");
    if (error != null && !error.isNull()) {
      String message = error.has("message") ? error.get("message").asString().toLowerCase(Locale.ROOT) : "";
      throw new IndexerException(message.contains("limit") || message.contains("rate") ? "RATE_LIMIT" : "RPC_ERROR");
    }
    JsonNode result = node == null ? null : node.get("result");
    if (result == null || result.isNull()) {
      throw new IndexerException("BAD_DATA");
    }
    return result;
  }

  /** the answer of nr_getAssetTransfers as transfers of {@code address} (the fee on the rows the address sent) */
  static Page parse(JsonNode result, String address, boolean out) throws IndexerException {
    List<CryptoWalletTransfer> list = new ArrayList<>();
    Map<String, String[]> names = new HashMap<>();
    JsonNode items = result.get("transfers");
    if (items != null && items.isArray()) {
      for (JsonNode t : items) {
        String category = text(t, "category");
        boolean token = "20".equals(category);
        boolean external = "external".equals(category);
        if (!token && !external && !"internal".equals(category)) {
          continue;
        }
        String hash = text(t, "hash");
        String from = lower(text(t, "from"));
        String to = lower(text(t, "to"));
        if (hash == null || !hash.matches("^0x[0-9a-fA-F]{64}$")) {
          throw new IndexerException("BAD_DATA");
        }
        CryptoWalletTransfer x = new CryptoWalletTransfer();
        x.setHash(hash.toLowerCase(Locale.ROOT));
        x.setBlock(parseHex(text(t, "blockNum")).longValue());
        x.setAt(Instant.ofEpochSecond(t.get("blockTimeStamp").asLong()));
        String contract = lower(text(t, "contractAddress"));
        x.setContract(token && contract != null && BscBalances.ADDRESS.matcher(contract).matches() ? contract : null);
        if (token && x.getContract() == null) {
          continue;
        }
        if (token) {
          names.putIfAbsent(x.getContract(), new String[] {text(t, "asset"), text(t, "name")});
        }
        x.setDirection(out ? CryptoWalletTransfer.OUT : CryptoWalletTransfer.IN);
        // a failed transaction moved nothing (its gas is paid all the same)
        String status = text(t, "receiptsStatus");
        boolean failed = status != null && (status.equals("0") || status.equals("0x0"));
        x.setRaw(failed ? java.math.BigInteger.ZERO : parseHex(text(t, "value")));
        x.setCounterparty(out ? to : from);
        String index = text(t, "logIndex") != null ? text(t, "logIndex") : text(t, "traceIndex");
        x.setRef(x.getHash() + ":" + (index == null ? "" : index) + ":" + category + ":" + x.getDirection()
            + (x.getContract() == null ? "" : ":" + x.getContract().substring(2, 10)));
        if (x.getRef().length() > 160) {
          x.setRef(x.getRef().substring(0, 160));
        }
        // the gas of a transaction the address sent: on its BNB row (value or not)
        if (out && external && address.equals(from)) {
          BigInteger gasUsed = parseHexOrNull(text(t, "gasUsed"));
          BigInteger gasPrice = parseHexOrNull(text(t, "gasPrice"));
          if (gasUsed != null && gasPrice != null) {
            x.setFeeWei(gasUsed.multiply(gasPrice));
          }
        }
        list.add(x);
      }
    }
    String next = text(result, "pageKey");
    return new Page(list, next == null || next.isBlank() ? null : next, names);
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    return v == null || v.isNull() ? null : v.isString() ? v.asString() : v.toString();
  }

  private static String lower(String s) {
    return s == null ? null : s.toLowerCase(Locale.ROOT);
  }

  static BigInteger parseHex(String hex) throws IndexerException {
    BigInteger v = parseHexOrNull(hex);
    if (v == null) {
      throw new IndexerException("BAD_DATA");
    }
    return v;
  }

  /**
   * a quantity of the indexer: hexadecimal with 0x ("0x5208"), decimal without it ("21000": NodeReal gives gasUsed and
   * gasPrice so; read as hex they made 818 BNB of gas out of 2, 03/12)
   */
  static BigInteger parseHexOrNull(String text) {
    if (text == null) {
      return null;
    }
    try {
      if (text.startsWith("0x") || text.startsWith("0X")) {
        String h = text.substring(2);
        return h.isEmpty() ? BigInteger.ZERO : h.matches("^[0-9a-fA-F]{1,80}$") ? new BigInteger(h, 16) : null;
      }
      return text.matches("^[0-9]{1,80}$") ? new BigInteger(text) : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
