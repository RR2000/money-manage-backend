package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * How a token seen in a wallet's history is judged, without the network: the spam signs that need no source, the
 * verdict from what the read-only sources said ({@link TokenChecks}), and the asset name it takes in the holdings.
 * <ul>
 *   <li>A link or a call to act in its name or symbol (".com", "t.me", "claim", "visit", "reward"...): SPAM.</li>
 *   <li>Unsolicited: every unit came in a transaction the wallet did not take part in (nothing of the user's went out
 *   in it) and none ever went out: SPAM (an airdrop nobody asked for).</li>
 *   <li>Otherwise the sources decide: a honeypot or scam flag: SPAM; a price id and enough DEX liquidity and volume:
 *   VALUED; a price id only: ILLIQUID; no price id: UNPRICED.</li>
 * </ul>
 * The user's choice is on top of all this ({@link CryptoWalletToken#counted()}).
 */
public final class TokenRules {

  /** DEX liquidity (USD) at least, to be counted without the user's say */
  public static final BigDecimal MIN_LIQUIDITY_USD = new BigDecimal("50000");
  /** traded in the last day (USD) at least */
  public static final BigDecimal MIN_VOLUME_USD = new BigDecimal("1000");

  private static final Pattern LINK = Pattern.compile(
      "(https?:|www\\.|t\\.me|\\.(com|io|org|net|xyz|app|site|online|top|vip|club|link|info|cc|gift|live|pro|me)\\b)");
  private static final Pattern CALL = Pattern.compile("(claim|visit|reward|airdrop|bonus|voucher|giveaway|redeem)");
  private static final Pattern SYMBOL_CHARS = Pattern.compile("[^A-Z0-9]");

  private TokenRules() {
  }

  /**
   * what the read-only sources said of a token; nulls: not known; complete: every source answered (false: judge it
   * again later, a busy source is no verdict)
   */
  public record Checks(boolean honeypot, boolean scamListed, String priceId, BigDecimal liquidityUsd,
                       BigDecimal volumeUsd, BigDecimal priceUsd, boolean complete) {
  }

  /** a link or a call to act in the name or the symbol */
  public static boolean spamText(String symbol, String name) {
    String text = ((symbol == null ? "" : symbol) + " " + (name == null ? "" : name)).toLowerCase(Locale.ROOT);
    return LINK.matcher(text).find() || CALL.matcher(text).find();
  }

  /**
   * the token contracts that only ever came in unasked: every incoming transfer is in a transaction where nothing of
   * the user's wallets went out, and no unit ever went out
   */
  public static Set<String> unsolicited(Collection<CryptoWalletTransfer> transfers) {
    Set<String> tokens = new HashSet<>();
    Set<String> active = new HashSet<>();
    Set<String> outHashes = new HashSet<>();
    for (CryptoWalletTransfer t : transfers) {
      if (CryptoWalletTransfer.OUT.equals(t.getDirection()) || t.getFeeWei() != null) {
        outHashes.add(t.getHash());
      }
    }
    for (CryptoWalletTransfer t : transfers) {
      if (t.getContract() == null) {
        continue;
      }
      tokens.add(t.getContract());
      if (CryptoWalletTransfer.OUT.equals(t.getDirection()) || outHashes.contains(t.getHash())) {
        active.add(t.getContract());
      }
    }
    tokens.removeAll(active);
    return tokens;
  }

  /**
   * the transfers of a wallet in an asset add up to its balance on the chain: tokens to the last raw unit (a
   * millionth of what moved at most), BNB within 0.002 (the gas of a transaction the indexer did not give)
   */
  public static boolean reconciles(java.math.BigInteger fromTransfers, java.math.BigInteger onChain,
                                   Collection<CryptoWalletTransfer> rows, boolean bnb) {
    java.math.BigInteger diff = fromTransfers.subtract(onChain).abs();
    if (bnb) {
      return diff.compareTo(new java.math.BigInteger("2000000000000000")) <= 0;
    }
    java.math.BigInteger moved = java.math.BigInteger.ZERO;
    for (CryptoWalletTransfer t : rows) {
      if (t.getRaw() != null) {
        moved = moved.add(t.getRaw());
      }
    }
    return diff.compareTo(moved.divide(java.math.BigInteger.valueOf(1_000_000)).max(java.math.BigInteger.ONE)) <= 0;
  }

  /** the verdict and its reason from the sources' answers */
  public static CryptoWalletToken.Verdict verdict(Checks c, StringBuilder reason) {
    if (c.honeypot()) {
      reason.append("HONEYPOT");
      return CryptoWalletToken.Verdict.SPAM;
    }
    if (c.scamListed()) {
      reason.append("SCAM_LIST");
      return CryptoWalletToken.Verdict.SPAM;
    }
    if (c.priceId() == null) {
      reason.append("NO_PRICE");
      return CryptoWalletToken.Verdict.UNPRICED;
    }
    boolean liquid = c.liquidityUsd() != null && c.liquidityUsd().compareTo(MIN_LIQUIDITY_USD) >= 0
        && c.volumeUsd() != null && c.volumeUsd().compareTo(MIN_VOLUME_USD) >= 0;
    reason.append(liquid ? "PRICED" : "LOW_LIQUIDITY");
    return liquid ? CryptoWalletToken.Verdict.VALUED : CryptoWalletToken.Verdict.ILLIQUID;
  }

  /** a symbol fit to be an asset name: letters and digits, upper case, at most 12 */
  public static String cleanSymbol(String symbol) {
    String s = SYMBOL_CHARS.matcher(symbol == null ? "" : symbol.toUpperCase(Locale.ROOT)).replaceAll("");
    return s.isEmpty() ? "TOKEN" : s.substring(0, Math.min(12, s.length()));
  }

  /** a name fit to be shown as text: printable ASCII, at most 60 */
  public static String cleanName(String name) {
    if (name == null) {
      return null;
    }
    String s = name.replaceAll("[^\\x20-\\x7E]", "").strip();
    return s.isEmpty() ? null : s.substring(0, Math.min(60, s.length()));
  }

  /**
   * the asset name of a counted token in the holdings: its symbol, unless a token of the list or another counted
   * token already has it (then the symbol and the end of the contract)
   */
  public static String asset(CryptoWalletToken token, Map<String, String> listed, Collection<CryptoWalletToken> counted) {
    String contract = token.contract();
    for (Map.Entry<String, String> e : listed.entrySet()) {
      if (e.getValue().equals(contract)) {
        return e.getKey();
      }
    }
    String symbol = cleanSymbol(token.getSymbol());
    List<String> taken = new ArrayList<>(listed.keySet());
    taken.add(BscBalances.NATIVE);
    for (CryptoWalletToken other : counted) {
      if (!other.contract().equals(contract) && cleanSymbol(other.getSymbol()).equals(symbol)) {
        taken.add(symbol);
      }
    }
    return taken.contains(symbol) ? symbol + "_" + contract.substring(38).toUpperCase(Locale.ROOT) : symbol;
  }
}
