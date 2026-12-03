package com.rondinella.moneymanageapi.crypto;

import com.rondinella.moneymanageapi.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The history of the watch-only wallets (BSC): every transfer from the indexer ({@link BscIndexer}) kept in
 * {@code crypto_wallet_transfer}, the tokens seen in it judged ({@link TokenRules}, {@link TokenChecks}) and kept in
 * {@code crypto_wallet_token} with the user's choice on top.
 * <ul>
 *   <li>One user at a time, one call at a time, a pause between calls; a wallet goes on from the block it reached
 *   (after a restart too); in the background after a wallet is added, after the daily reading and when asked.</li>
 *   <li>Movements ({@link #movements}): the transfers before a wallet's first reading, of BNB and of the counted tokens
 *   only, DEPOSIT in and WITHDRAWAL out, and the gas the wallet paid as a FEE in BNB. Spam and the tokens not counted
 *   never become movements (no income, no value). An asset whose units would go below zero (something the indexer
 *   did not see) keeps no history at all: its cost is then its value at the first reading, as without an indexer.</li>
 *   <li>Counted tokens outside the list of {@link BscBalances} are read in every daily reading too, and priced by their
 *   price id (CoinGecko) or, whitelisted without one, at the DEX price in euro (through the USDT price of the day).</li>
 * </ul>
 */
@Slf4j
@Service
public class WalletHistory {

  static final ZoneId ZONE = ZoneId.of("Europe/Rome");
  private static final BigDecimal WEI = BigDecimal.TEN.pow(18);
  /** a token's verdict is checked again after this */
  static final Duration RECHECK = Duration.ofDays(30);

  private final CryptoWalletRepository wallets;
  private final CryptoWalletTransferRepository transfers;
  private final CryptoWalletTokenRepository tokens;
  private final BscIndexer indexer;
  private final TokenChecks checks;
  private final BscBalances bsc;
  private final CryptoPrices prices;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final boolean enabled;
  private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
  private final Set<String> queued = java.util.concurrent.ConcurrentHashMap.newKeySet();
  private final AtomicBoolean running = new AtomicBoolean();
  /** between two calls to the indexer */
  long pauseMs = 400;

  public WalletHistory(CryptoWalletRepository wallets, CryptoWalletTransferRepository transfers,
                       CryptoWalletTokenRepository tokens, BscIndexer indexer, TokenChecks checks, BscBalances bsc,
                       CryptoPrices prices, JdbcTemplate jdbc, PlatformTransactionManager transactions,
                       @Value("${app.crypto.wallets.enabled:true}") boolean enabled) {
    this.wallets = wallets;
    this.transfers = transfers;
    this.tokens = tokens;
    this.indexer = indexer;
    this.checks = checks;
    this.bsc = bsc;
    this.prices = prices;
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(transactions);
    this.enabled = enabled;
  }

  public boolean configured() {
    return indexer.configured();
  }

  // ---- in the background, one user at a time

  /** the history of every wallet of this user (schema), later; nothing where no indexer is set up */
  public void later(String schema) {
    if (!enabled || !indexer.configured() || !queued.add(schema)) {
      return;
    }
    queue.add(schema);
    if (running.compareAndSet(false, true)) {
      Thread.ofVirtual().name("wallet-history").start(this::drain);
    }
  }

  private void drain() {
    try {
      String schema;
      while ((schema = queue.poll()) != null) {
        queued.remove(schema);
        try {
          String s = schema;
          TenantContext.runAs(s, () -> {
            run(LocalDate.now(ZONE));
            return 0;
          });
        } catch (RuntimeException e) {
          log.warn("Wallet history: a user's run stopped ({})", e.getClass().getSimpleName());
        }
      }
    } finally {
      running.set(false);
      if (!queue.isEmpty() && running.compareAndSet(false, true)) {
        Thread.ofVirtual().name("wallet-history").start(this::drain);
      }
    }
  }

  /** every wallet of the current user read up to the last block, then its tokens judged */
  void run(LocalDate today) {
    long head;
    try {
      head = indexer.head();
    } catch (IOException e) {
      log.warn("Wallet history: no head block ({})", e.getMessage());
      return;
    }
    for (CryptoWallet w : wallets.findAllByOrderByIdAsc()) {
      scan(w, head);
    }
    judge(today);
  }

  /** a wallet from the block it reached to {@code head}, window by window (each one stored before the next) */
  void scan(CryptoWallet w, long head) {
    Set<String> seen = new HashSet<>(transfers.refs(w.getId()));
    long from = w.getHistoryNextBlock() == null ? 0 : w.getHistoryNextBlock();
    int added = 0;
    try {
      while (from <= head) {
        long to = Math.min(from + BscIndexer.WINDOW, head);
        List<CryptoWalletTransfer> window = new ArrayList<>();
        Map<String, String[]> names = new HashMap<>();
        for (boolean out : new boolean[] {true, false}) {
          String key = null;
          do {
            BscIndexer.Page page = call(w.getAddress(), from, to, out, key);
            window.addAll(page.transfers());
            page.names().forEach(names::putIfAbsent);
            key = page.pageKey();
          } while (key != null);
        }
        long next = to + 1;
        List<CryptoWalletTransfer> fresh = new ArrayList<>();
        for (CryptoWalletTransfer t : window) {
          if (seen.add(t.getRef())) {
            t.setWalletId(w.getId());
            fresh.add(t);
          }
        }
        tx.executeWithoutResult(s -> {
          names.forEach((contract, n) -> {
            CryptoWalletToken.Key id = new CryptoWalletToken.Key(BscBalances.CHAIN, contract);
            if (!tokens.existsById(id)) {
              CryptoWalletToken token = new CryptoWalletToken();
              token.setId(id);
              token.setSymbol(TokenRules.cleanSymbol(n[0]));
              token.setName(TokenRules.cleanName(n[1]));
              // what the judging reads: the token's own text, cleaned only for showing
              token.setReason(TokenRules.spamText(n[0], n[1]) ? "LINK_IN_NAME" : null);
              token.setVerdict(CryptoWalletToken.Verdict.PENDING);
              tokens.save(token);
            }
          });
          transfers.saveAll(fresh);
          wallets.historyReached(w.getId(), next, Instant.now());
        });
        added += fresh.size();
        from = next;
      }
      if (added > 0) {
        log.info("Wallet history: wallet {} up to block {}, {} transfers more", w.getId(), head, added);
      }
    } catch (IOException e) {
      String code = e instanceof BscIndexer.IndexerException ie ? ie.code : "UNREACHABLE";
      log.warn("Wallet history: wallet {} stopped at block {} ({})", w.getId(), from, code);
      wallets.historyFailed(w.getId(), code);
    } catch (RuntimeException e) {
      log.warn("Wallet history: wallet {} stopped at block {} ({})", w.getId(), from, e.getClass().getSimpleName());
      wallets.historyFailed(w.getId(), "NOT_STORED");
    }
  }

  /** one page, called again a few times when the indexer is busy */
  private BscIndexer.Page call(String address, long from, long to, boolean out, String key) throws IOException {
    for (int i = 0; ; i++) {
      pause(pauseMs);
      try {
        return indexer.page(address, from, to, out, key);
      } catch (BscIndexer.IndexerException e) {
        boolean busy = e.code.equals("RATE_LIMIT") || e.code.equals("HTTP_429") || e.code.startsWith("HTTP_5")
            || e.code.equals("UNREACHABLE");
        if (!busy || i >= 3) {
          throw e;
        }
        pause(5000L << i);
      }
    }
  }

  /** the tokens of the user's transfers: new ones stored, the ones not judged (or judged long ago) judged */
  void judge(LocalDate today) {
    List<CryptoWalletTransfer> all = transfers.findAllByOrderByWalletIdAscBlockAscIdAsc();
    Map<String, CryptoWalletToken> known = new HashMap<>();
    tokens.findAll().forEach(t -> known.put(t.contract(), t));
    Map<String, String> listed = listed();
    Set<String> unsolicited = TokenRules.unsolicited(all);
    Set<String> contracts = new LinkedHashSet<>();
    all.forEach(t -> {
      if (t.getContract() != null) {
        contracts.add(t.getContract());
      }
    });
    for (String contract : contracts) {
      CryptoWalletToken token = known.get(contract);
      if (token == null) {
        continue;
      }
      boolean due = token.getCheckedAt() == null || token.getCheckedAt().isBefore(Instant.now().minus(RECHECK));
      if (!due) {
        continue;
      }
      if (listed.containsValue(contract)) {
        token.setVerdict(CryptoWalletToken.Verdict.VALUED);
        token.setReason("LISTED");
      } else if ("LINK_IN_NAME".equals(token.getReason()) || TokenRules.spamText(token.getSymbol(), token.getName())) {
        token.setVerdict(CryptoWalletToken.Verdict.SPAM);
        token.setReason("LINK_IN_NAME");
      } else if (unsolicited.contains(contract)) {
        token.setVerdict(CryptoWalletToken.Verdict.SPAM);
        token.setReason("UNSOLICITED");
      } else {
        TokenRules.Checks c = checks.check(contract);
        if (!c.complete()) {
          // a busy source is no verdict: judged again at the next run
          token.setReason("SOURCE_BUSY");
          tokens.save(token);
          continue;
        }
        StringBuilder reason = new StringBuilder();
        token.setVerdict(TokenRules.verdict(c, reason));
        token.setReason(reason.toString());
        token.setPriceId(c.priceId());
        token.setLiquidityUsd(c.liquidityUsd() == null ? null : c.liquidityUsd().setScale(2, RoundingMode.HALF_UP));
        token.setVolumeUsd(c.volumeUsd() == null ? null : c.volumeUsd().setScale(2, RoundingMode.HALF_UP));
        token.setPriceUsd(c.priceUsd());
      }
      token.setCheckedAt(Instant.now());
      tokens.save(token);
    }
    fillDecimals();
    priceCounted(today);
  }

  /** the price ids of the counted tokens registered; the whitelisted ones without one at today's DEX price */
  void priceCounted(LocalDate today) {
    List<CryptoWalletToken> counted = counted();
    Map<String, String> listed = listed();
    boolean registered = false;
    BigDecimal usdt = null;
    for (CryptoWalletToken t : counted) {
      if (listed.containsValue(t.contract())) {
        continue;
      }
      String asset = TokenRules.asset(t, listed, counted);
      if (t.getPriceId() != null) {
        registered |= prices.register(asset, t.getPriceId()) > 0;
      } else if (t.getPriceUsd() != null) {
        if (usdt == null) {
          usdt = prices.lastPrice("USDT", today);
        }
        if (usdt != null) {
          prices.register(asset, null);
          jdbc.update("INSERT INTO public.crypto_price (symbol, day, eur) VALUES (?, ?, ?) ON CONFLICT (symbol, day) DO NOTHING",
              asset, Date.valueOf(today), t.getPriceUsd().multiply(usdt).setScale(18, RoundingMode.HALF_UP));
        }
      }
    }
    if (registered) {
      prices.refreshInBackground();
    }
  }

  // ---- what the holdings and the readings see

  /** the tokens the user counts (verdict VALUED or whitelisted), with their decimals known or not */
  public List<CryptoWalletToken> counted() {
    return tokens.findAllByOrderBySymbolAsc().stream().filter(CryptoWalletToken::counted).toList();
  }

  /** the counted tokens outside the list, as tokens to read: asset name and contract */
  public List<BscBalances.Token> extraTokens() {
    List<CryptoWalletToken> counted = counted();
    Map<String, String> listed = listed();
    List<BscBalances.Token> out = new ArrayList<>();
    for (CryptoWalletToken t : counted) {
      if (!listed.containsValue(t.contract())) {
        out.add(new BscBalances.Token(TokenRules.asset(t, listed, counted), t.contract()));
      }
    }
    return out;
  }

  /** the list of BscBalances: asset -> contract */
  Map<String, String> listed() {
    Map<String, String> out = new LinkedHashMap<>();
    bsc.tokens().forEach(t -> out.put(t.symbol(), t.contract()));
    return out;
  }

  /**
   * the movements of the wallets' history: before each wallet's first reading ({@code firstReading}, null: all), BNB
   * and the counted tokens in and out, and the gas paid; the tokens' decimals as stored (unknown: left out)
   */
  public static List<CryptoMovement> movements(CryptoWallet w, List<CryptoWalletTransfer> rows, LocalDate firstReading,
                                               Map<String, CryptoWalletToken> countedByContract,
                                               Map<String, String> assetByContract) {
    List<CryptoMovement> out = new ArrayList<>();
    String source = w.source();
    for (CryptoWalletTransfer t : rows) {
      LocalDate day = t.getAt().atZone(ZONE).toLocalDate();
      if (firstReading != null && !day.isBefore(firstReading)) {
        continue;
      }
      if (t.getFeeWei() != null && t.getFeeWei().signum() > 0) {
        out.add(movement(source, CryptoMovement.Kind.FEE, day, BscBalances.NATIVE, wei(t.getFeeWei()),
            "WALLETFEE:" + w.getId() + ":" + t.getHash()));
      }
      if (t.getRaw() == null || t.getRaw().signum() == 0) {
        continue;
      }
      String asset;
      BigDecimal units;
      if (t.getContract() == null) {
        asset = BscBalances.NATIVE;
        units = wei(t.getRaw());
      } else {
        CryptoWalletToken token = countedByContract.get(t.getContract());
        if (token == null || token.getDecimals() == null) {
          continue;
        }
        asset = assetByContract.get(t.getContract());
        units = new BigDecimal(t.getRaw(), token.getDecimals());
      }
      if (asset == null || units.compareTo(new BigDecimal("1e20")) >= 0) {
        continue;
      }
      boolean in = CryptoWalletTransfer.IN.equals(t.getDirection());
      out.add(movement(source, in ? CryptoMovement.Kind.DEPOSIT : CryptoMovement.Kind.WITHDRAWAL, day, asset,
          units.setScale(Math.min(18, Math.max(units.scale(), 0)), RoundingMode.DOWN),
          "WALLETTX:" + w.getId() + ":" + t.getRef()));
    }
    return consistent(out);
  }

  /** the movements of the assets whose units never go below zero (a little dust aside), in the order given */
  static List<CryptoMovement> consistent(List<CryptoMovement> movements) {
    Map<String, BigDecimal> units = new HashMap<>();
    Map<String, BigDecimal> moved = new HashMap<>();
    Set<String> broken = new HashSet<>();
    for (CryptoMovement m : movements) {
      BigDecimal u = CryptoPortfolio.in(m.getKind()) ? m.getUnits() : m.getUnits().negate();
      BigDecimal now = units.merge(m.getAsset(), u, BigDecimal::add);
      BigDecimal total = moved.merge(m.getAsset(), m.getUnits(), BigDecimal::add);
      // dust: a millionth of what moved
      if (now.signum() < 0 && now.abs().compareTo(total.multiply(new BigDecimal("0.000001"))) > 0) {
        broken.add(m.getAsset());
      }
    }
    if (!broken.isEmpty()) {
      log.info("Wallet history: no history for {} (units below zero: a transfer the indexer did not give)", broken);
    }
    return movements.stream().filter(m -> !broken.contains(m.getAsset())).toList();
  }

  private static BigDecimal wei(BigInteger raw) {
    return new BigDecimal(raw).divide(WEI, 18, RoundingMode.DOWN);
  }

  private static CryptoMovement movement(String source, CryptoMovement.Kind kind, LocalDate day, String asset,
                                         BigDecimal units, String key) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(source);
    m.setKind(kind);
    m.setDay(day);
    m.setAsset(asset);
    m.setUnits(units);
    m.setKey(key);
    return m;
  }

  /** the decimals of the counted tokens that miss them, from the node (a read of the contract) */
  void fillDecimals() {
    for (CryptoWalletToken t : counted()) {
      if (t.getDecimals() == null) {
        try {
          t.setDecimals(bsc.decimalsOf(t.contract()));
          tokens.save(t);
        } catch (IOException | RuntimeException e) {
          log.info("Wallet history: no decimals for {} ({})", t.contract(), e.getClass().getSimpleName());
        }
      }
    }
  }

  private static void pause(long ms) {
    if (ms <= 0) {
      return;
    }
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted");
    }
  }
}
