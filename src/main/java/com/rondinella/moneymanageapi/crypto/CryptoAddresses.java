package com.rondinella.moneymanageapi.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The addresses the wallets traded with, looked up once on the chain (server side, never from the user's device):
 * whether each is a contract ({@code eth_getCode}) and, for a contract, its name, symbol, token0/token1 (a liquidity
 * pair) and factory/WETH (a router). The answers are kept ({@link CryptoAddress}); the wallets' transfers can be listed
 * with them.
 */
@Service
public class CryptoAddresses {

  private static final Logger log = LoggerFactory.getLogger(CryptoAddresses.class);
  static final String NAME = "0x06fdde03";
  static final String SYMBOL = "0x95d89b41";
  static final String TOKEN0 = "0x0dfe1681";
  static final String TOKEN1 = "0xd21220a7";
  static final String FACTORY = "0xc45a0155";
  static final String WETH = "0xad5c4648";
  /** at most this many lookups at a time (a few calls each to the node) */
  public static final int MAX_CHECKS = 400;
  public static final int MAX_LISTED = 500;

  private final CryptoAddressRepository addresses;
  private final CryptoWalletTransferRepository transfers;
  private final CryptoWalletRepository wallets;
  private final CryptoWalletTokenRepository tokens;
  private final BscBalances bsc;
  private final long pauseMs;

  public CryptoAddresses(CryptoAddressRepository addresses, CryptoWalletTransferRepository transfers,
                         CryptoWalletRepository wallets, CryptoWalletTokenRepository tokens, BscBalances bsc,
                         @Value("${app.crypto.addresses.pause-ms:150}") long pauseMs) {
    this.addresses = addresses;
    this.transfers = transfers;
    this.wallets = wallets;
    this.tokens = tokens;
    this.bsc = bsc;
    this.pauseMs = pauseMs;
  }

  /** an address as the API shows it; {@code kind} null: not looked up yet */
  public record View(String address, Boolean contract, CryptoAddress.Kind kind, String name, String symbol, String token0,
                     String token1) {
  }

  /** what a lookup round did: addresses asked, looked up now, contracts among all known, failures, still to look up */
  public record Check(int asked, int checked, int contracts, int failed, int left) {
  }

  /** the addresses known to be contracts where money can stay (see {@link #holdsMoney}) */
  @Transactional(readOnly = true)
  public Set<String> contracts() {
    return holdingMoney(addresses.findAll());
  }

  /** the addresses among these where money can stay (see {@link #holdsMoney}) */
  static Set<String> holdingMoney(Iterable<CryptoAddress> all) {
    Set<String> out = new HashSet<>();
    all.forEach(a -> {
      if (holdsMoney(a)) {
        out.add(a.getAddress());
      }
    });
    return out;
  }

  /**
   * Whether money sent to an address can stay there as a position: a contract, but not a swap router, which only
   * passes a swap on (a swap whose other leg is a token the wallets do not track is a buy or a sale, not a position).
   */
  static boolean holdsMoney(CryptoAddress a) {
    return a.isContract() && a.getKind() != CryptoAddress.Kind.ROUTER;
  }

  /** one address, looked up now when not known yet (or {@code refresh}) */
  @Transactional
  public View view(String address, boolean refresh) {
    String a = normal(address);
    CryptoAddress known = addresses.findById(a).orElse(null);
    if (known == null || refresh) {
      try {
        known = addresses.save(lookup(a));
      } catch (IOException e) {
        throw new com.rondinella.moneymanageapi.common.ApiError(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
            "CHAIN_UNREACHABLE", "CHAIN_UNREACHABLE");
      }
    }
    return view(known);
  }

  /**
   * The counterparties of the wallets that matter (BNB, the quote tokens, the tokens the user counts; never the wallets
   * themselves) looked up, those not known yet, {@code max} at most ({@link #MAX_CHECKS} at most): a round can be asked
   * again until nothing is left. No transaction around it: each answer is saved as it comes.
   */
  public Check ensure(int max) {
    Set<String> wanted = counterparties();
    Set<String> known = new HashSet<>();
    addresses.findAll().forEach(a -> known.add(a.getAddress()));
    List<String> missing = wanted.stream().filter(a -> !known.contains(a)).sorted().toList();
    int checked = 0;
    int failed = 0;
    for (String a : missing.stream().limit(Math.max(1, Math.min(max, MAX_CHECKS))).toList()) {
      try {
        addresses.save(lookup(a));
        checked++;
      } catch (IOException | RuntimeException e) {
        failed++;
        log.info("Address lookup: {} not read ({})", a, e.getClass().getSimpleName());
      }
      pause();
    }
    int contracts = (int) addresses.findAll().stream().filter(CryptoAddress::isContract).count();
    return new Check(wanted.size(), checked, contracts, failed, Math.max(0, missing.size() - checked - failed));
  }

  /** the counterparties of the transfers in BNB, in the quote tokens and in the counted tokens, not the own wallets */
  Set<String> counterparties() {
    Set<String> own = own();
    Set<String> relevant = new HashSet<>();
    bsc.tokens().forEach(t -> relevant.add(t.contract()));
    tokens.findAll().forEach(t -> {
      if (t.counted()) {
        relevant.add(t.contract());
      }
    });
    Set<String> out = new LinkedHashSet<>();
    for (CryptoWalletTransfer t : transfers.findAllByOrderByWalletIdAscBlockAscIdAsc()) {
      String cp = t.getCounterparty();
      if (cp != null && !own.contains(cp.toLowerCase(Locale.ROOT))
          && (t.getContract() == null || relevant.contains(t.getContract()))) {
        out.add(cp.toLowerCase(Locale.ROOT));
      }
    }
    return out;
  }

  Set<String> own() {
    Set<String> own = new HashSet<>();
    wallets.findAll().forEach(w -> own.add(w.getAddress().toLowerCase(Locale.ROOT)));
    return own;
  }

  /** the address read from the chain: code or not, then what the contract says of itself */
  CryptoAddress lookup(String address) throws IOException {
    CryptoAddress a = new CryptoAddress();
    a.setAddress(address);
    a.setCheckedAt(Instant.now());
    boolean code = bsc.hasCode(address);
    a.setContract(code);
    if (!code) {
      a.setKind(CryptoAddress.Kind.WALLET);
      return a;
    }
    a.setName(bsc.callText(address, NAME));
    a.setSymbol(cut(bsc.callText(address, SYMBOL), 40));
    a.setToken0(bsc.callAddress(address, TOKEN0));
    a.setToken1(a.getToken0() == null ? null : bsc.callAddress(address, TOKEN1));
    a.setKind(kind(a, a.getToken0() == null ? bsc.callAddress(address, FACTORY) : null,
        a.getToken0() == null ? bsc.callAddress(address, WETH) : null));
    return a;
  }

  static CryptoAddress.Kind kind(CryptoAddress a, String factory, String weth) {
    if (a.getToken0() != null && a.getToken1() != null) {
      return CryptoAddress.Kind.LP;
    }
    if (factory != null && weth != null) {
      return CryptoAddress.Kind.ROUTER;
    }
    if (a.getSymbol() != null) {
      return CryptoAddress.Kind.TOKEN;
    }
    return CryptoAddress.Kind.CONTRACT;
  }

  // ---- the wallets' transfers, with their counterparties

  /** a transfer of a wallet: asset (BNB or the token's symbol), units when the decimals are known */
  public record TransferView(long id, String wallet, String hash, Instant at, String asset, String contract,
                             String direction, BigDecimal units, String counterparty, View counterpartyIs) {
  }

  /**
   * The transfers of the wallets, oldest first, {@link #MAX_LISTED} at most: between two days, with one counterparty,
   * of one transaction or one asset (symbol or contract), as asked.
   */
  @Transactional(readOnly = true)
  public List<TransferView> transfers(LocalDate from, LocalDate to, String counterparty, String hash, String asset) {
    Map<Long, String> walletAddress = new HashMap<>();
    wallets.findAll().forEach(w -> walletAddress.put(w.getId(), w.getAddress()));
    Map<String, CryptoWalletToken> byContract = new HashMap<>();
    tokens.findAll().forEach(t -> byContract.put(t.contract(), t));
    Map<String, CryptoAddress> known = new HashMap<>();
    addresses.findAll().forEach(a -> known.put(a.getAddress(), a));
    String cp = counterparty == null || counterparty.isBlank() ? null : normal(counterparty);
    String h = hash == null || hash.isBlank() ? null : hash.strip().toLowerCase(Locale.ROOT);
    String as = asset == null || asset.isBlank() ? null : asset.strip();
    List<TransferView> out = new ArrayList<>();
    for (CryptoWalletTransfer t : transfers.findAllByOrderByWalletIdAscBlockAscIdAsc().stream()
        .sorted(Comparator.comparing(CryptoWalletTransfer::getAt).thenComparing(CryptoWalletTransfer::getId)).toList()) {
      LocalDate day = t.getAt().atZone(TokenPerformance.ZONE).toLocalDate();
      if ((from != null && day.isBefore(from)) || (to != null && day.isAfter(to))
          || (cp != null && !cp.equalsIgnoreCase(t.getCounterparty()))
          || (h != null && !h.equalsIgnoreCase(t.getHash()))) {
        continue;
      }
      CryptoWalletToken token = t.getContract() == null ? null : byContract.get(t.getContract());
      String symbol = t.getContract() == null ? BscBalances.NATIVE
          : token != null && token.getSymbol() != null ? token.getSymbol() : bscSymbol(t.getContract());
      if (as != null && !as.equalsIgnoreCase(symbol) && !as.equalsIgnoreCase(t.getContract())) {
        continue;
      }
      Integer decimals = t.getContract() == null ? Integer.valueOf(BscBalances.NATIVE_DECIMALS)
          : token == null ? null : token.getDecimals();
      BigDecimal units = t.getRaw() == null || decimals == null ? null
          : new BigDecimal(t.getRaw() == null ? BigInteger.ZERO : t.getRaw(), decimals).stripTrailingZeros();
      String c = t.getCounterparty() == null ? null : t.getCounterparty().toLowerCase(Locale.ROOT);
      out.add(new TransferView(t.getId(), walletAddress.get(t.getWalletId()), t.getHash(), t.getAt(), symbol,
          t.getContract(), t.getDirection(), units, c, c == null ? null : view(known.get(c), c)));
      if (out.size() >= MAX_LISTED) {
        break;
      }
    }
    return out;
  }

  private String bscSymbol(String contract) {
    return bsc.tokens().stream().filter(t -> t.contract().equals(contract)).map(BscBalances.Token::symbol).findFirst()
        .orElse(contract);
  }

  private static View view(CryptoAddress a) {
    return new View(a.getAddress(), a.isContract(), a.getKind(), a.getName(), a.getSymbol(), a.getToken0(), a.getToken1());
  }

  private static View view(CryptoAddress a, String address) {
    return a == null ? new View(address, null, null, null, null, null, null) : view(a);
  }

  static String normal(String address) {
    String a = address == null ? "" : address.strip().toLowerCase(Locale.ROOT);
    if (!BscBalances.ADDRESS.matcher(a).matches()) {
      throw new com.rondinella.moneymanageapi.common.ApiError(org.springframework.http.HttpStatus.BAD_REQUEST,
          "ADDRESS_INVALID", "ADDRESS_INVALID");
    }
    return a;
  }

  private static String cut(String s, int max) {
    return s == null ? null : s.length() > max ? s.substring(0, max) : s;
  }

  private void pause() {
    if (pauseMs <= 0) {
      return;
    }
    try {
      Thread.sleep(pauseMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
