package com.rondinella.moneymanageapi.crypto;

import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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
 * <p>The movements before the first reading need an indexer ({@link WalletHistoryReader}), not set up: until then the
 * cost of a wallet is its value on the day of its first reading.
 */
@Slf4j
@Service
public class CryptoWallets {

  public static final int MAX_LABEL = 16;

  public record Balance(String asset, BigDecimal units, BigDecimal price, BigDecimal value) {
  }

  /** a wallet with the balances of its last reading (the assets with units only) */
  public record WalletView(Long id, String chain, String address, String label, String source, Instant createdAt,
                           Instant lastRefreshAt, String lastError, LocalDate firstDay, LocalDate lastDay,
                           List<Balance> balances, BigDecimal value) {
  }

  /**
   * @param enabled           false: the server does not read the chain (refresh refused)
   * @param historyConfigured false: no indexer, the history of a wallet starts at its first reading
   * @param assets            what is read on each chain: the coin and the tokens of the list
   */
  public record Wallets(boolean enabled, boolean historyConfigured, List<String> chains, List<String> assets,
                        List<WalletView> wallets) {
  }

  public record WalletRequest(String chain, String address, String label) {
  }

  private final CryptoWalletRepository wallets;
  private final CryptoWalletBalanceRepository balances;
  private final BscBalances bsc;
  private final CryptoPrices prices;
  private final UserRepository users;
  private final WalletHistoryReader history;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

  public CryptoWallets(CryptoWalletRepository wallets, CryptoWalletBalanceRepository balances, BscBalances bsc,
                       CryptoPrices prices, UserRepository users, ObjectProvider<WalletHistoryReader> history,
                       PlatformTransactionManager transactions,
                       @Value("${app.crypto.wallets.enabled:true}") boolean enabled) {
    this.wallets = wallets;
    this.balances = balances;
    this.bsc = bsc;
    this.prices = prices;
    this.users = users;
    this.history = history.getIfAvailable(() -> WalletHistoryReader.NONE);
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
      views.add(view(w, byWallet.getOrDefault(w.getId(), List.of()), pricer, today));
    }
    List<String> read = new ArrayList<>();
    read.add(BscBalances.NATIVE);
    bsc.tokens().forEach(t -> read.add(t.symbol()));
    return new Wallets(enabled, history.configured(), List.of(BscBalances.CHAIN), read, views);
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
    return view(w, List.of(), new CryptoPortfolio.Pricer(List.of(), Map.of()), today());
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
    List<CryptoWallet> all = wallets.findAllByOrderByIdAsc();
    if (all.isEmpty()) {
      return List.of();
    }
    Map<Long, List<CryptoWalletBalance>> byWallet = readings();
    List<CryptoMovement> out = new ArrayList<>();
    for (CryptoWallet w : all) {
      out.addAll(WalletMovements.of(w, byWallet.getOrDefault(w.getId(), List.of()), stored));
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
        failed += TenantContext.runAs(TenantContext.schemaOf(user.getId()), () -> refreshAll(day));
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
      } catch (RuntimeException e) {
        log.warn("Crypto wallets: first reading failed ({})", e.getClass().getSimpleName());
      }
    });
  }

  /** every wallet of the current user; how many could not be read */
  int refreshAll(LocalDate day) {
    String schema = TenantContext.current();
    return withLock(schema, () -> {
      int failed = 0;
      for (CryptoWallet w : wallets.findAllByOrderByIdAsc()) {
        if (refresh(w, day) != null) {
          failed++;
        }
      }
      return failed;
    });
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
      units = bsc.read(w.getAddress());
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
                                 LocalDate today) {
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
        days.isEmpty() ? null : days.lastKey(), last, total);
  }
}
