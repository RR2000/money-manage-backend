package com.rondinella.moneymanageapi.crypto;

import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Watch-only wallets of the user (BSC): added by their public address, read by the server from a public node
 * ({@link BscBalances}) once a day ({@code app.crypto.wallets.cron}), right after a wallet is added (in the background)
 * and when the user asks; each reading is kept as the balances of that day. Their holdings are the source
 * "BSC &lt;label&gt;" in the crypto overview and in the net worth from the first reading on ({@link WalletMovements}).
 * {@code app.crypto.wallets.enabled=false} (the tests): no node is ever called.
 * <p>The movements before the first reading come from the indexer ({@link WalletHistory}), when one is set up: only BNB
 * and the tokens the user counts; without it the cost of a wallet is its value on the day of its first reading. The
 * tokens seen in the history are listed with the server's verdict (valued, illiquid, unpriced, spam) and the user's
 * choice on top (whitelist, spam, hidden).
 */
@Slf4j
@Service
public class CryptoWallets {

  public static final int MAX_LABEL = 16;

  public record Balance(String asset, BigDecimal units, BigDecimal price, BigDecimal value) {
  }

  /**
   * a wallet with the balances of its last reading (the assets with units only); history: the first block not read
   * yet (0: not started), when, what stopped it, how many transfers are known
   */
  public record WalletView(Long id, String chain, String address, String label, String source, Instant createdAt,
                           Instant lastRefreshAt, String lastError, LocalDate firstDay, LocalDate lastDay,
                           List<Balance> balances, BigDecimal value, long historyNextBlock, Instant historyScannedAt,
                           String historyError, long historyTransfers) {
  }

  /**
   * a token seen in the history: counted (in the holdings and the totals) or not, and why; illiquid: counted although
   * it has no price or too little liquidity (whitelisted); asset: its name in the holdings when counted
   */
  public record TokenView(String chain, String contract, String symbol, String name, String verdict, String reason,
                          String choice, boolean counted, boolean illiquid, String asset, String priceId,
                          BigDecimal liquidityUsd, BigDecimal volumeUsd, boolean inHistory, String units) {
  }

  public record TokenChoice(String choice) {
  }

  /**
   * @param enabled           false: the server does not read the chain (refresh refused)
   * @param historyConfigured false: no indexer, the history of a wallet starts at its first reading
   * @param assets            what is read on each chain: the coin and the tokens of the list
   */
  public record Wallets(boolean enabled, boolean historyConfigured, List<String> chains, List<String> assets,
                        List<WalletView> wallets, List<TokenView> tokens) {
  }

  public record WalletRequest(String chain, String address, String label) {
  }

  private final CryptoWalletRepository wallets;
  private final CryptoWalletBalanceRepository balances;
  private final BscBalances bsc;
  private final CryptoPrices prices;
  private final UserRepository users;
  private final WalletHistory history;
  private final CryptoWalletTransferRepository transfers;
  private final CryptoWalletTokenRepository tokens;
  private final CryptoWalletUnitsRepository units;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
  private final CryptoAddressRepository addresses;
  /** whether the views count the DeFi positions unless asked otherwise ({@code ?defi=}) */
  private final boolean defi;

  public boolean defiByDefault() {
    return defi;
  }

  public CryptoWallets(CryptoWalletRepository wallets, CryptoWalletBalanceRepository balances, BscBalances bsc,
                       CryptoPrices prices, UserRepository users, WalletHistory history,
                       CryptoWalletTransferRepository transfers, CryptoWalletTokenRepository tokens,
                       CryptoWalletUnitsRepository units, PlatformTransactionManager transactions,
                       CryptoAddressRepository addresses,
                       @Value("${app.crypto.wallets.enabled:true}") boolean enabled,
                       @Value("${app.crypto.defi.enabled:false}") boolean defi) {
    this.addresses = addresses;
    this.defi = defi;
    this.wallets = wallets;
    this.balances = balances;
    this.bsc = bsc;
    this.prices = prices;
    this.users = users;
    this.history = history;
    this.transfers = transfers;
    this.tokens = tokens;
    this.units = units;
    this.tx = new TransactionTemplate(transactions);
    this.enabled = enabled;
  }

  static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }

  // ---- the wallets of the current user

  @Transactional(readOnly = true)
  public Wallets list(LocalDate today) {
    List<CryptoWallet> all = wallets.findAllByOrderByIdAsc();
    Map<Long, List<CryptoWalletBalance>> byWallet = readings();
    Set<String> assets = new TreeSet<>();
    byWallet.values().forEach(rows -> rows.forEach(b -> assets.add(b.getAsset())));
    CryptoPortfolio.Pricer pricer = new CryptoPortfolio.Pricer(List.of(), prices.prices(assets));
    List<WalletView> views = new ArrayList<>();
    for (CryptoWallet w : all) {
      views.add(view(w, byWallet.getOrDefault(w.getId(), List.of()), pricer, today, transfers.countByWalletId(w.getId())));
    }
    List<String> read = new ArrayList<>();
    read.add(BscBalances.NATIVE);
    bsc.tokens().forEach(t -> read.add(t.symbol()));
    history.extraTokens().forEach(t -> read.add(t.symbol()));
    return new Wallets(enabled, history.configured(), List.of(BscBalances.CHAIN), read, views, tokenViews());
  }

  private List<TokenView> tokenViews() {
    List<CryptoWalletToken> all = tokens.findAllByOrderBySymbolAsc();
    List<CryptoWalletToken> history = all.stream().filter(CryptoWalletToken::inHistory).toList();
    Map<String, String> listed = this.history.listed();
    // the worst check of a token over the wallets: UNREADABLE, REBUILT, RECONCILED
    Map<String, String> checks = new HashMap<>();
    for (CryptoWalletUnits u : units.findAllByOrderByWalletIdAscContractAsc()) {
      checks.merge(u.getContract(), u.getStatus(), (a, b) -> rank(a) >= rank(b) ? a : b);
    }
    List<TokenView> out = new ArrayList<>();
    for (CryptoWalletToken t : all) {
      boolean c = t.counted();
      boolean illiquid = c && t.getVerdict() != CryptoWalletToken.Verdict.VALUED;
      out.add(new TokenView(t.getId().getChain(), t.contract(), t.getSymbol(), t.getName(),
          t.getVerdict() == null ? null : t.getVerdict().name(), t.getReason(),
          t.getChoice() == null ? null : t.getChoice().name(), c, illiquid,
          t.inHistory() ? TokenRules.asset(t, listed, history) : null, t.getPriceId(), t.getLiquidityUsd(),
          t.getVolumeUsd(), t.inHistory(), checks.get(t.contract())));
    }
    return out;
  }

  private static int rank(String status) {
    return CryptoWalletUnits.UNREADABLE.equals(status) ? 2 : CryptoWalletUnits.REBUILT.equals(status) ? 1 : 0;
  }

  /** the user's say on a token: WHITELIST, SPAM, HIDDEN, or null (back to the server's verdict) */
  public TokenView choose(String contract, TokenChoice body) {
    String c = contract == null ? "" : contract.strip().toLowerCase(Locale.ROOT);
    CryptoWalletToken t = tokens.findById(new CryptoWalletToken.Key(BscBalances.CHAIN, c)).orElseThrow(
        () -> new ApiError(HttpStatus.NOT_FOUND, "TOKEN_NOT_FOUND", "No such token in the history of the wallets"));
    String raw = body == null || body.choice() == null || body.choice().isBlank() ? null
        : body.choice().strip().toUpperCase(Locale.ROOT);
    CryptoWalletToken.Choice choice;
    try {
      choice = raw == null ? null : CryptoWalletToken.Choice.valueOf(raw);
    } catch (IllegalArgumentException e) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "TOKEN_CHOICE", "The choice is WHITELIST, SPAM, HIDDEN or empty");
    }
    t.setChoice(choice);
    tokens.saveAndFlush(t);
    if (enabled) {
      // a token counted now: its decimals, its price and a reading with it, in the background
      String schema = TenantContext.current();
      Thread.ofVirtual().name("crypto-wallet-token").start(() -> {
        try {
          TenantContext.runAs(schema, () -> withLock(schema, () -> {
            history.fillDecimals();
            history.priceCounted(today());
            return refreshAllLocked(today());
          }));
        } catch (RuntimeException e) {
          log.warn("Crypto wallets: token choice follow-up failed ({})", e.getClass().getSimpleName());
        }
      });
    }
    return tokenViews().stream().filter(v -> v.contract().equals(c)).findFirst().orElseThrow();
  }

  /**
   * what the user made on each token of his wallets (every token, spam included) from his own swaps, winners first,
   * and what came into and went out of the wallets from outside ({@link TokenPerformance})
   */
  @Transactional(readOnly = true)
  public TokenPerformance.Result performance(LocalDate today) {
    return performance(today, defi);
  }

  /** the same, with the DeFi positions apart ({@code withDefi}) or counted as money in and out */
  @Transactional(readOnly = true)
  public TokenPerformance.Result performance(LocalDate today, boolean withDefi) {
    List<CryptoWalletToken> all = tokens.findAllByOrderBySymbolAsc();
    Map<String, CryptoWalletToken> byContract = new HashMap<>();
    all.forEach(t -> byContract.put(t.contract(), t));
    Map<String, String> listed = history.listed();
    Map<String, String> quotes = new HashMap<>();
    listed.forEach((asset, contract) -> {
      if (List.of("WBNB", "BUSD", "USDT", "USDC").contains(asset)) {
        quotes.put(contract, asset);
      }
    });
    Set<String> own = new java.util.HashSet<>();
    wallets.findAll().forEach(w -> own.add(w.getAddress()));
    List<CryptoWalletToken> inHistory = history.inHistory();
    Map<String, String> assetByContract = new HashMap<>();
    inHistory.forEach(t -> assetByContract.put(t.contract(), TokenRules.asset(t, listed, inHistory)));
    Set<String> assets = new java.util.HashSet<>(List.of("BNB", "BUSD", "USDT", "USDC", "BTC"));
    assets.addAll(assetByContract.values());
    Map<String, NavigableMap<LocalDate, BigDecimal>> stored = prices.prices(assets);
    Map<String, BigDecimal> todayEur = new HashMap<>();
    assetByContract.forEach((contract, asset) -> {
      NavigableMap<LocalDate, BigDecimal> s = WalletPrices.market(asset, stored);
      Map.Entry<LocalDate, BigDecimal> e = s == null ? null : s.floorEntry(today);
      if (e != null && !e.getKey().isBefore(today.minusDays(7))) {
        todayEur.put(contract, e.getValue());
      }
    });
    Map<String, java.math.BigInteger> held = new HashMap<>();
    for (CryptoWalletUnits u : units.findAllByOrderByWalletIdAscContractAsc()) {
      if (!u.getContract().isEmpty() && u.getOnChain() != null) {
        held.merge(u.getContract(), u.getOnChain(), java.math.BigInteger::add);
      }
    }
    List<CryptoWalletTransfer> rows = transfers.findAllByOrderByWalletIdAscBlockAscIdAsc();
    return TokenPerformance.compute(rows, byContract, quotes, own, stored, held, todayEur,
        withDefi ? positions(rows) : Set.of());
  }

  /** the contracts the wallets put money into (DeFi positions, see {@link DefiPositions}) */
  Set<String> positions(List<CryptoWalletTransfer> rows) {
    Set<String> contracts = new java.util.HashSet<>();
    addresses.findAll().forEach(a -> {
      if (a.isContract()) {
        contracts.add(a.getAddress());
      }
    });
    if (contracts.isEmpty()) {
      return Set.of();
    }
    Set<String> own = new java.util.HashSet<>();
    wallets.findAll().forEach(w -> own.add(w.getAddress().toLowerCase(java.util.Locale.ROOT)));
    Set<String> relevant = new java.util.HashSet<>();
    bsc.tokens().forEach(t -> relevant.add(t.contract()));
    tokens.findAll().forEach(t -> {
      if (t.counted()) {
        relevant.add(t.contract());
      }
    });
    return DefiPositions.counterparties(rows, contracts, own, c -> c == null || relevant.contains(c));
  }

  /** the labels the chain gave the contracts, by address */
  Map<String, CryptoAddress> addressBook() {
    Map<String, CryptoAddress> out = new HashMap<>();
    addresses.findAll().forEach(a -> out.put(a.getAddress(), a));
    return out;
  }

  /** the asset name of each token of the history, by contract */
  @Transactional(readOnly = true)
  public Map<String, String> assetNames() {
    List<CryptoWalletToken> inHistory = history.inHistory();
    Map<String, String> listed = history.listed();
    Map<String, String> out = new HashMap<>();
    inHistory.forEach(t -> out.put(t.contract(), TokenRules.asset(t, listed, inHistory)));
    return out;
  }

  /** the history of every wallet of the user read now, in the background (where an indexer is set up) */
  public void historyNow() {
    if (!enabled || !history.configured()) {
      throw new ApiError(HttpStatus.CONFLICT, "WALLET_HISTORY_OFF", "This server has no indexer for the history of the wallets");
    }
    history.later(TenantContext.current());
  }

  /** a wallet more; read right away in the background */
  public WalletView add(WalletRequest body) {
    WalletRequest request = body == null ? new WalletRequest(null, null, null) : body;
    String chain = request.chain() == null || request.chain().isBlank() ? BscBalances.CHAIN
        : request.chain().strip().toUpperCase(Locale.ROOT);
    if (!BscBalances.CHAIN.equals(chain)) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "WALLET_CHAIN", "Only BSC wallets for now");
    }
    String address = request.address() == null ? "" : request.address().strip().toLowerCase(Locale.ROOT);
    if (!BscBalances.ADDRESS.matcher(address).matches()) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "WALLET_ADDRESS", "The address is 0x and 40 hex characters");
    }
    String label = request.label() == null || request.label().isBlank()
        ? address.substring(0, 6) + ".." + address.substring(38) : request.label().strip();
    if (label.length() > MAX_LABEL || label.contains("|")) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "WALLET_LABEL", "The label is at most " + MAX_LABEL + " characters",
          Map.of("max", MAX_LABEL));
    }
    for (CryptoWallet w : wallets.findAll()) {
      if (w.getChain().equals(chain) && w.getAddress().equals(address)) {
        throw new ApiError(HttpStatus.CONFLICT, "WALLET_EXISTS", "This wallet is there already");
      }
      if (w.getLabel().equalsIgnoreCase(label)) {
        throw new ApiError(HttpStatus.CONFLICT, "WALLET_LABEL_TAKEN", "Another wallet has this label");
      }
    }
    CryptoWallet w = new CryptoWallet();
    w.setChain(chain);
    w.setAddress(address);
    w.setLabel(label);
    w.setCreatedAt(Instant.now());
    wallets.saveAndFlush(w);
    if (enabled) {
      refreshLater(TenantContext.current(), w.getId());
    }
    return view(w, List.of(), new CryptoPortfolio.Pricer(List.of(), Map.of()), today(), 0);
  }

  /** the wallet and its readings */
  @Transactional
  public void delete(long id) {
    CryptoWallet w = wallets.findById(id).orElseThrow(
        () -> new ApiError(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND", "No such wallet"));
    wallets.delete(w);
  }

  /** every wallet of the user read now; a wallet that cannot be read keeps its last balances and says why */
  public Wallets refreshNow() {
    if (!enabled) {
      throw new ApiError(HttpStatus.CONFLICT, "WALLETS_OFF", "This server does not read the wallets");
    }
    LocalDate day = today();
    refreshAll(day);
    return list(day);
  }

  // ---- what the overview and the net worth see

  /** the readings of every wallet of the current user as movements (see {@link WalletMovements}) */
  List<CryptoMovement> movements(List<CryptoMovement> stored) {
    return movements(stored, defi);
  }

  /** the same, the movements with the DeFi positions marked ({@code withDefi}) or not */
  List<CryptoMovement> movements(List<CryptoMovement> stored, boolean withDefi) {
    List<CryptoWallet> all = wallets.findAllByOrderByIdAsc();
    if (all.isEmpty()) {
      return List.of();
    }
    Map<Long, List<CryptoWalletBalance>> byWallet = readings();
    // the history: BNB and the counted tokens, before each wallet's first reading
    Map<Long, List<CryptoWalletTransfer>> rows = new HashMap<>();
    transfers.findAllByOrderByWalletIdAscBlockAscIdAsc().forEach(
        t -> rows.computeIfAbsent(t.getWalletId(), k -> new ArrayList<>()).add(t));
    List<CryptoWalletToken> inHistory = history.inHistory();
    Map<String, String> listed = history.listed();
    Map<String, CryptoWalletToken> countedByContract = new HashMap<>();
    Map<String, String> assetByContract = new HashMap<>();
    for (CryptoWalletToken t : inHistory) {
      countedByContract.put(t.contract(), t);
      assetByContract.put(t.contract(), TokenRules.asset(t, listed, inHistory));
    }
    List<CryptoMovement> out = new ArrayList<>();
    List<CryptoWalletTransfer> every = new ArrayList<>();
    rows.values().forEach(every::addAll);
    Set<String> positions = withDefi ? positions(every) : Set.of();
    for (CryptoWallet w : all) {
      List<CryptoWalletBalance> readings = byWallet.getOrDefault(w.getId(), List.of());
      LocalDate first = readings.stream().map(CryptoWalletBalance::getDay).min(Comparator.naturalOrder()).orElse(null);
      List<CryptoMovement> past = WalletHistory.movements(w, rows.getOrDefault(w.getId(), List.of()), first,
          countedByContract, assetByContract);
      DefiPositions.mark(past, positions);
      out.addAll(past);
      List<CryptoMovement> known = new ArrayList<>(stored);
      known.addAll(past);
      out.addAll(WalletMovements.of(w, readings, known));
    }
    return out;
  }

  /**
   * the prices of the wallet tokens that no exchange holds ({@code exchangeAssets} are left to the market prices as
   * they are): every past day from the market, else the own swaps, else 0, never from a later day ({@link WalletPrices})
   */
  @Transactional(readOnly = true)
  public Map<String, NavigableMap<LocalDate, BigDecimal>> prices(Map<String, NavigableMap<LocalDate, BigDecimal>> stored,
                                                                Set<String> exchangeAssets, LocalDate today) {
    List<CryptoWalletToken> inHistory = history.inHistory();
    if (inHistory.isEmpty()) {
      return Map.of();
    }
    Map<String, String> listed = history.listed();
    Map<String, CryptoWalletToken> byContract = new HashMap<>();
    Map<String, String> assetByContract = new HashMap<>();
    for (CryptoWalletToken t : inHistory) {
      byContract.put(t.contract(), t);
      assetByContract.put(t.contract(), TokenRules.asset(t, listed, inHistory));
    }
    Map<String, NavigableMap<LocalDate, BigDecimal>> implied = WalletHistory.swapPrices(
        transfers.findAllByOrderByWalletIdAscBlockAscIdAsc(), byContract, assetByContract, listed, stored);
    Map<String, NavigableMap<LocalDate, BigDecimal>> out = new HashMap<>();
    for (CryptoWalletToken t : inHistory) {
      String asset = assetByContract.get(t.contract());
      if (asset == null || exchangeAssets.contains(asset) || BscBalances.NATIVE.equals(asset)) {
        continue;
      }
      out.put(asset, WalletPrices.series(WalletPrices.market(asset, stored), implied.get(asset), today, t.counted()));
    }
    return out;
  }

  // ---- readings

  /** once a day, every wallet of every user (none where the server does not read the chain) */
  @Scheduled(cron = "${app.crypto.wallets.cron:0 30 5 * * *}", zone = "Europe/Rome")
  public void daily() {
    if (!enabled) {
      return;
    }
    LocalDate day = today();
    int failed = 0;
    for (User user : users.findAll()) {
      try {
        String schema = TenantContext.schemaOf(user.getId());
        failed += TenantContext.runAs(schema, () -> refreshAll(day));
        history.later(schema);
      } catch (RuntimeException e) {
        log.warn("Crypto wallets: daily reading failed for a user ({})", e.getClass().getSimpleName());
      }
    }
    log.info("Crypto wallets: daily reading done, {} wallets not read", failed);
  }

  private void refreshLater(String schema, Long id) {
    Thread.ofVirtual().name("crypto-wallet").start(() -> {
      try {
        TenantContext.runAs(schema, () -> withLock(schema, () -> {
          wallets.findById(id).ifPresent(w -> refresh(w, today()));
          return 0;
        }));
        history.later(schema);
      } catch (RuntimeException e) {
        log.warn("Crypto wallets: first reading failed ({})", e.getClass().getSimpleName());
      }
    });
  }

  /** every wallet of the current user; how many could not be read */
  int refreshAll(LocalDate day) {
    String schema = TenantContext.current();
    return withLock(schema, () -> refreshAllLocked(day));
  }

  private int refreshAllLocked(LocalDate day) {
    int failed = 0;
    for (CryptoWallet w : wallets.findAllByOrderByIdAsc()) {
      if (refresh(w, day) != null) {
        failed++;
      }
    }
    return failed;
  }

  private <T> T withLock(String schema, java.util.function.Supplier<T> work) {
    ReentrantLock lock = locks.computeIfAbsent(schema, s -> new ReentrantLock());
    lock.lock();
    try {
      return work.get();
    } finally {
      lock.unlock();
    }
  }

  /** one wallet read and its balances of {@code day} stored (a reading of the same day replaced); the error or null */
  String refresh(CryptoWallet w, LocalDate day) {
    Map<String, BigDecimal> units;
    try {
      units = bsc.read(w.getAddress(), history.extraTokens());
    } catch (BscBalances.RpcException e) {
      return failed(w, e.code);
    } catch (IOException e) {
      return failed(w, "UNREACHABLE");
    } catch (RuntimeException e) {
      return failed(w, "BAD_DATA");
    }
    try {
      tx.executeWithoutResult(s -> {
        balances.deleteDay(w.getId(), day);
        units.forEach((asset, u) -> {
          CryptoWalletBalance b = new CryptoWalletBalance();
          b.setWalletId(w.getId());
          b.setDay(day);
          b.setAsset(asset);
          b.setUnits(u);
          balances.save(b);
        });
        wallets.refreshed(w.getId(), Instant.now());
      });
    } catch (RuntimeException e) {
      // deleted while it was read, most likely
      log.warn("Crypto wallets: wallet {} not stored ({})", w.getId(), e.getClass().getSimpleName());
      return "NOT_STORED";
    }
    Set<String> held = new TreeSet<>();
    units.forEach((asset, u) -> {
      if (u.signum() > 0) {
        held.add(asset);
      }
    });
    // the prices of the assets never held before, from now on
    if (prices.register(held) > 0) {
      prices.refreshInBackground();
    }
    return null;
  }

  private String failed(CryptoWallet w, String code) {
    log.warn("Crypto wallets: wallet {} not read ({})", w.getId(), code);
    wallets.failed(w.getId(), code);
    return code;
  }

  private Map<Long, List<CryptoWalletBalance>> readings() {
    Map<Long, List<CryptoWalletBalance>> out = new HashMap<>();
    for (CryptoWalletBalance b : balances.findAllByOrderByWalletIdAscDayAscAssetAsc()) {
      out.computeIfAbsent(b.getWalletId(), k -> new ArrayList<>()).add(b);
    }
    return out;
  }

  private static WalletView view(CryptoWallet w, List<CryptoWalletBalance> rows, CryptoPortfolio.Pricer pricer,
                                 LocalDate today, long historyTransfers) {
    NavigableMap<LocalDate, List<CryptoWalletBalance>> days = new TreeMap<>();
    rows.forEach(b -> days.computeIfAbsent(b.getDay(), d -> new ArrayList<>()).add(b));
    List<Balance> last = new ArrayList<>();
    BigDecimal total = BigDecimal.ZERO;
    if (!days.isEmpty()) {
      for (CryptoWalletBalance b : days.lastEntry().getValue()) {
        if (b.getUnits().signum() == 0) {
          continue;
        }
        BigDecimal price = pricer.on(b.getAsset(), today);
        BigDecimal value = price == null ? null : b.getUnits().multiply(price).setScale(2, RoundingMode.HALF_UP);
        if (value != null) {
          total = total.add(value);
        }
        last.add(new Balance(b.getAsset(), b.getUnits().stripTrailingZeros(), price, value));
      }
      last.sort(Comparator.comparing((Balance b) -> b.value() == null ? BigDecimal.ZERO : b.value()).reversed());
    }
    return new WalletView(w.getId(), w.getChain(), w.getAddress(), w.getLabel(), w.source(), w.getCreatedAt(),
        w.getLastRefreshAt(), w.getLastError(), days.isEmpty() ? null : days.firstKey(),
        days.isEmpty() ? null : days.lastKey(), last, total,
        w.getHistoryNextBlock() == null ? 0 : w.getHistoryNextBlock(), w.getHistoryScannedAt(), w.getHistoryError(),
        historyTransfers);
  }
}
