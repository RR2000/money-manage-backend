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
import java.util.NavigableMap;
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
  private final CryptoHistory priceHistory;
  private final CryptoWalletUnitsRepository units;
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
                       CryptoPrices prices, CryptoHistory priceHistory, CryptoWalletUnitsRepository units,
                       JdbcTemplate jdbc, PlatformTransactionManager transactions,
                       @Value("${app.crypto.wallets.enabled:true}") boolean enabled) {
    this.wallets = wallets;
    this.transfers = transfers;
    this.tokens = tokens;
    this.indexer = indexer;
    this.checks = checks;
    this.bsc = bsc;
    this.prices = prices;
    this.priceHistory = priceHistory;
    this.units = units;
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
    for (CryptoWallet w : wallets.findAllByOrderByIdAsc()) {
      reconcile(w, head);
    }
    backfill();
  }

  /** the market history of the wallet tokens that have a market (listed, valued, or with a price id) */
  void backfill() {
    Map<String, LocalDate> first = new HashMap<>();
    List<CryptoWalletToken> history = inHistory();
    Map<String, String> listed = listed();
    Map<String, CryptoWalletToken> byContract = new HashMap<>();
    history.forEach(t -> byContract.put(t.contract(), t));
    for (CryptoWalletTransfer t : transfers.findAllByOrderByWalletIdAscBlockAscIdAsc()) {
      CryptoWalletToken token = t.getContract() == null ? null : byContract.get(t.getContract());
      if (token == null || !(listed.containsValue(token.contract()) || token.getPriceId() != null)) {
        continue;
      }
      String asset = TokenRules.asset(token, listed, history);
      String market = WalletPrices.ALIASES.getOrDefault(asset, asset);
      first.merge(market, t.getAt().atZone(ZONE).toLocalDate(), (a, b) -> a.isBefore(b) ? a : b);
    }
    priceHistory.backfillInBackground(first);
  }

  // ---- the history checked against the chain

  /**
   * each asset of the wallet in the history (BNB and the tokens that are not spam): the transfers added up and compared
   * with the balance on the chain at {@code head}; where they differ (reflection, fee-on-transfer, rebasing tokens, or a
   * transfer the indexer did not give) the balance after each transfer is read from the chain at its block, and the
   * units follow those balances
   */
  void reconcile(CryptoWallet w, long head) {
    List<CryptoWalletTransfer> rows = transfers.findAllByOrderByWalletIdAscBlockAscIdAsc().stream()
        .filter(t -> t.getWalletId().equals(w.getId())).toList();
    Set<String> history = new HashSet<>();
    inHistory().forEach(t -> history.add(t.contract()));
    Map<String, List<CryptoWalletTransfer>> byAsset = new LinkedHashMap<>();
    for (CryptoWalletTransfer t : rows) {
      if (t.getContract() == null || history.contains(t.getContract())) {
        byAsset.computeIfAbsent(t.getContract() == null ? "" : t.getContract(), k -> new ArrayList<>()).add(t);
      }
    }
    // BNB also moves with the gas of transactions that carry no BNB row: on the rows with a fee
    rows.stream().filter(t -> t.getFeeWei() != null && t.getFeeWei().signum() > 0 && t.getContract() != null)
        .forEach(t -> byAsset.computeIfAbsent("", k -> new ArrayList<>()).add(t));
    for (Map.Entry<String, List<CryptoWalletTransfer>> e : byAsset.entrySet()) {
      String contract = e.getKey().isEmpty() ? null : e.getKey();
      List<CryptoWalletTransfer> list = e.getValue().stream().distinct()
          .sorted(java.util.Comparator.comparing(CryptoWalletTransfer::getBlock).thenComparing(CryptoWalletTransfer::getId))
          .toList();
      BigInteger sum = sum(list, contract);
      CryptoWalletUnits check = units.findByWalletIdAndContract(w.getId(), e.getKey()).orElseGet(() -> {
        CryptoWalletUnits c = new CryptoWalletUnits();
        c.setWalletId(w.getId());
        c.setContract(e.getKey());
        return c;
      });
      check.setFromTransfers(sum);
      check.setCheckedAt(Instant.now());
      try {
        pause(pauseMs);
        BigInteger chain = indexer.balanceAt(contract, w.getAddress(), head);
        check.setOnChain(chain);
        boolean rebuilt = CryptoWalletUnits.REBUILT.equals(check.getStatus());
        if (!rebuilt && TokenRules.reconciles(sum, chain, list, contract == null)) {
          check.setStatus(CryptoWalletUnits.RECONCILED);
        } else {
          int read = rebuild(w, contract, list);
          check.setStatus(CryptoWalletUnits.REBUILT);
          if (read > 0) {
            log.info("Wallet history: wallet {} {} rebuilt from the chain ({} blocks read)", w.getId(),
                contract == null ? "BNB" : contract, read);
          }
        }
      } catch (IOException | RuntimeException ex) {
        log.info("Wallet history: wallet {} {} not checked ({})", w.getId(), contract == null ? "BNB" : contract,
            ex instanceof BscIndexer.IndexerException ie ? ie.code : ex.getClass().getSimpleName());
        if (check.getStatus() == null) {
          check.setStatus(CryptoWalletUnits.UNREADABLE);
        }
      }
      units.save(check);
    }
  }

  /** the transfers added up: in minus out (and, for BNB, the gas paid) */
  static BigInteger sum(List<CryptoWalletTransfer> list, String contract) {
    BigInteger s = BigInteger.ZERO;
    for (CryptoWalletTransfer t : list) {
      if (java.util.Objects.equals(t.getContract(), contract) && t.getRaw() != null) {
        s = CryptoWalletTransfer.IN.equals(t.getDirection()) ? s.add(t.getRaw()) : s.subtract(t.getRaw());
      }
      if (contract == null && t.getFeeWei() != null) {
        s = s.subtract(t.getFeeWei());
      }
    }
    return s;
  }

  /** the balance after each block of {@code list} read from the chain (the rows that miss it only); blocks read */
  private int rebuild(CryptoWallet w, String contract, List<CryptoWalletTransfer> list) throws IOException {
    Map<Long, BigInteger> byBlock = new HashMap<>();
    List<CryptoWalletTransfer> changed = new ArrayList<>();
    int read = 0;
    for (CryptoWalletTransfer t : list) {
      if (!java.util.Objects.equals(t.getContract(), contract) && !(contract == null && t.getFeeWei() != null)) {
        continue;
      }
      if (contract == null && t.getContract() != null) {
        // a token row that carries the gas: the BNB balance of its block goes on the BNB rows; none here
        continue;
      }
      if (t.getBalanceAfter() != null) {
        byBlock.putIfAbsent(t.getBlock(), t.getBalanceAfter());
        continue;
      }
      BigInteger b = byBlock.get(t.getBlock());
      if (b == null) {
        pause(pauseMs);
        b = indexer.balanceAt(contract, w.getAddress(), t.getBlock());
        byBlock.put(t.getBlock(), b);
        read++;
      }
      t.setBalanceAfter(b);
      changed.add(t);
    }
    transfers.saveAll(changed);
    return read;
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

  /** the tokens the user counts today (verdict VALUED or whitelisted), with their decimals known or not */
  public List<CryptoWalletToken> counted() {
    return tokens.findAllByOrderBySymbolAsc().stream().filter(CryptoWalletToken::counted).toList();
  }

  /** the tokens of the history: all but spam */
  public List<CryptoWalletToken> inHistory() {
    return tokens.findAllByOrderBySymbolAsc().stream().filter(CryptoWalletToken::inHistory).toList();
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
   * and the tokens of the history in and out, and the gas paid; the tokens' decimals as stored (unknown: left out).
   * An asset rebuilt from the chain (every row of it has the balance after its block): BNB moves by the changes of that
   * balance instead (the gas included); a token moves by its transfers, as any other, and what the balance did apart
   * from them in a block is a movement of its own: more is reflections (EARN_REWARD, before the transfers), less is the
   * token's fee (FEE, after them). So a sale stays a sale even when the reflections since the last block were more than
   * the units sold (KABOSU, 11/05/2021), and the swap is seen.
   */
  public static List<CryptoMovement> movements(CryptoWallet w, List<CryptoWalletTransfer> rows, LocalDate firstReading,
                                               Map<String, CryptoWalletToken> countedByContract,
                                               Map<String, String> assetByContract) {
    List<CryptoMovement> out = new ArrayList<>();
    String source = w.source();
    Set<String> rebuilt = rebuilt(rows);
    Map<CryptoMovement, CryptoWalletTransfer> rowOf = new java.util.IdentityHashMap<>();
    Map<String, BigInteger> lastBalance = new HashMap<>();
    // a token rebuilt from the chain: what its transfers moved in each block (in minus out)
    Map<String, BigInteger> signedInBlock = new HashMap<>();
    for (CryptoWalletTransfer t : rows) {
      if (t.getContract() != null && rebuilt.contains(t.getContract()) && t.getRaw() != null) {
        signedInBlock.merge(t.getContract() + "|" + t.getBlock(),
            CryptoWalletTransfer.IN.equals(t.getDirection()) ? t.getRaw() : t.getRaw().negate(), BigInteger::add);
      }
    }
    Set<String> residualDone = new HashSet<>();
    for (CryptoWalletTransfer t : rows) {
      LocalDate day = t.getAt().atZone(ZONE).toLocalDate();
      if (firstReading != null && !day.isBefore(firstReading)) {
        continue;
      }
      String key = t.getContract() == null ? "" : t.getContract();
      if (rebuilt.contains(key) && t.getContract() != null) {
        CryptoWalletToken token = countedByContract.get(t.getContract());
        String asset = assetByContract.get(t.getContract());
        String block = key + "|" + t.getBlock();
        BigInteger before = lastBalance.getOrDefault(key, BigInteger.ZERO);
        lastBalance.put(key, t.getBalanceAfter());
        if (asset == null || token == null || token.getDecimals() == null) {
          continue;
        }
        // what the balance did apart from the transfers of the block: reflections (more) or the token's fee (less)
        BigInteger residual = BigInteger.ZERO;
        if (residualDone.add(block)) {
          residual = t.getBalanceAfter().subtract(before).subtract(signedInBlock.getOrDefault(block, BigInteger.ZERO));
        }
        if (residual.signum() > 0) {
          reflection(out, w, t, source, day, asset, residual, token.getDecimals(), CryptoMovement.Kind.EARN_REWARD);
        }
        BigInteger raw = t.getRaw() == null ? BigInteger.ZERO : t.getRaw();
        BigDecimal u = new BigDecimal(raw, token.getDecimals());
        if (raw.signum() != 0 && u.compareTo(new BigDecimal("1e20")) < 0) {
          boolean in = CryptoWalletTransfer.IN.equals(t.getDirection());
          out.add(movement(source, in ? CryptoMovement.Kind.DEPOSIT : CryptoMovement.Kind.WITHDRAWAL, day, asset,
              u.setScale(Math.min(18, Math.max(u.scale(), 0)), RoundingMode.DOWN), "WALLETBAL:" + w.getId() + ":" + t.getRef()));
          rowOf.put(out.getLast(), t);
          out.getLast().setChainTx(t.getHash());
          out.getLast().setCounterparty(t.getCounterparty() == null ? null : t.getCounterparty().toLowerCase(java.util.Locale.ROOT));
        }
        if (residual.signum() < 0) {
          reflection(out, w, t, source, day, asset, residual.negate(), token.getDecimals(), CryptoMovement.Kind.FEE);
        }
        continue;
      }
      if (rebuilt.contains(key)) {
        BigInteger before = lastBalance.getOrDefault(key, BigInteger.ZERO);
        BigInteger change = t.getBalanceAfter().subtract(before);
        lastBalance.put(key, t.getBalanceAfter());
        if (change.signum() == 0) {
          continue;
        }
        String asset = t.getContract() == null ? BscBalances.NATIVE : assetByContract.get(t.getContract());
        CryptoWalletToken token = t.getContract() == null ? null : countedByContract.get(t.getContract());
        if (asset == null || (token != null && token.getDecimals() == null) || (t.getContract() != null && token == null)) {
          continue;
        }
        BigDecimal u = t.getContract() == null ? wei(change.abs()) : new BigDecimal(change.abs(), token.getDecimals());
        if (u.compareTo(new BigDecimal("1e20")) >= 0) {
          continue;
        }
        out.add(movement(source, change.signum() > 0 ? CryptoMovement.Kind.DEPOSIT : CryptoMovement.Kind.WITHDRAWAL, day,
            asset, u.setScale(Math.min(18, Math.max(u.scale(), 0)), RoundingMode.DOWN),
            "WALLETBAL:" + w.getId() + ":" + t.getRef()));
        rowOf.put(out.getLast(), t);
        out.getLast().setChainTx(t.getHash());
        out.getLast().setCounterparty(t.getCounterparty() == null ? null : t.getCounterparty().toLowerCase(java.util.Locale.ROOT));
        continue;
      }
      if (t.getFeeWei() != null && t.getFeeWei().signum() > 0 && !rebuilt.contains("")) {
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
      rowOf.put(out.getLast(), t);
      out.getLast().setChainTx(t.getHash());
      out.getLast().setCounterparty(t.getCounterparty() == null ? null : t.getCounterparty().toLowerCase(java.util.Locale.ROOT));
    }
    swaps(out, rowOf);
    return consistent(out);
  }

  /**
   * a transaction where the wallet gave some assets and got others is a swap: what went out is a SELL, what came in a
   * BUY, both at the time of the block, so the swap realises its gain (the values are set with the prices, see
   * {@link WalletPrices#valueSwaps}); for the taxes it is a trade between crypto (CryptoFiscal)
   */
  static void swaps(List<CryptoMovement> movements, Map<CryptoMovement, CryptoWalletTransfer> rowOf) {
    Map<String, List<CryptoMovement>> byHash = new LinkedHashMap<>();
    for (CryptoMovement m : movements) {
      CryptoWalletTransfer t = rowOf.get(m);
      if (t != null && (m.getKind() == CryptoMovement.Kind.DEPOSIT || m.getKind() == CryptoMovement.Kind.WITHDRAWAL)) {
        byHash.computeIfAbsent(t.getHash(), k -> new ArrayList<>()).add(m);
      }
    }
    byHash.forEach((hash, legs) -> {
      Set<String> inAssets = new HashSet<>();
      Set<String> outAssets = new HashSet<>();
      legs.forEach(m -> (m.getKind() == CryptoMovement.Kind.DEPOSIT ? inAssets : outAssets).add(m.getAsset()));
      if (inAssets.isEmpty() || outAssets.isEmpty() || inAssets.equals(outAssets)) {
        return;
      }
      java.time.LocalDateTime time = java.time.LocalDateTime.ofInstant(rowOf.get(legs.getFirst()).getAt(),
          java.time.ZoneOffset.UTC);
      for (CryptoMovement m : legs) {
        m.setKind(m.getKind() == CryptoMovement.Kind.DEPOSIT ? CryptoMovement.Kind.BUY : CryptoMovement.Kind.SELL);
        m.setTradedAt(time);
      }
    });
  }

  /** the assets (contract, '' for BNB) whose every row has the balance after its block */
  static Set<String> rebuilt(List<CryptoWalletTransfer> rows) {
    Set<String> all = new HashSet<>();
    Set<String> missing = new HashSet<>();
    for (CryptoWalletTransfer t : rows) {
      String key = t.getContract() == null ? "" : t.getContract();
      all.add(key);
      if (t.getBalanceAfter() == null) {
        missing.add(key);
      }
    }
    all.removeAll(missing);
    return all;
  }

  /** the euro price a unit of the tokens of the history, from the user's own swaps, by asset and day */
  public static Map<String, NavigableMap<LocalDate, BigDecimal>> swapPrices(List<CryptoWalletTransfer> rows,
                                                                          Map<String, CryptoWalletToken> byContract,
                                                                          Map<String, String> assetByContract,
                                                                          Map<String, String> listed,
                                                                          Map<String, NavigableMap<LocalDate, BigDecimal>> stored) {
    Map<String, List<WalletPrices.Leg>> legs = new HashMap<>();
    Map<String, LocalDate> days = new HashMap<>();
    for (CryptoWalletTransfer t : rows) {
      if (t.getRaw() == null || t.getRaw().signum() == 0) {
        continue;
      }
      String asset;
      BigDecimal u;
      if (t.getContract() == null) {
        asset = BscBalances.NATIVE;
        u = wei(t.getRaw());
      } else {
        CryptoWalletToken token = byContract.get(t.getContract());
        asset = assetByContract.get(t.getContract());
        if (token == null || asset == null || token.getDecimals() == null) {
          continue;
        }
        u = new BigDecimal(t.getRaw(), token.getDecimals());
      }
      String tx = t.getWalletId() + ":" + t.getHash();
      legs.computeIfAbsent(tx, k -> new ArrayList<>()).add(new WalletPrices.Leg(asset, u, CryptoWalletTransfer.IN.equals(t.getDirection())));
      days.put(tx, t.getAt().atZone(ZONE).toLocalDate());
    }
    List<String> quotes = new ArrayList<>(List.of(BscBalances.NATIVE));
    for (String q : List.of("WBNB", "BUSD", "USDT", "USDC")) {
      if (listed.containsKey(q)) {
        quotes.add(q);
      }
    }
    return WalletPrices.implied(legs, days, quotes, stored);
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

  /**
   * the euro of a unit that a reflection token gives its holders: 0, no income (the units come at no cost, and their
   * sale is all gain). null would value them at the price of the day, like any reward
   */
  static final BigDecimal REFLECTION_UNIT_PRICE = BigDecimal.ZERO;

  /** what a rebuilt token's balance did apart from its transfers: reflections (EARN_REWARD) or the token's fee (FEE) */
  private static void reflection(List<CryptoMovement> out, CryptoWallet w, CryptoWalletTransfer t, String source,
                                 LocalDate day, String asset, BigInteger raw, int decimals, CryptoMovement.Kind kind) {
    BigDecimal u = new BigDecimal(raw, decimals);
    if (u.compareTo(new BigDecimal("1e20")) >= 0) {
      return;
    }
    CryptoMovement m = movement(source, kind, day, asset, u.setScale(Math.min(18, Math.max(u.scale(), 0)), RoundingMode.DOWN),
        "WALLETREFL:" + w.getId() + ":" + t.getRef());
    if (kind == CryptoMovement.Kind.EARN_REWARD && REFLECTION_UNIT_PRICE != null) {
      m.setValue(m.getUnits().multiply(REFLECTION_UNIT_PRICE));
    }
    m.setChainTx(t.getHash());
    out.add(m);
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

  /** the decimals of the tokens of the history that miss them, from the node (a read of the contract) */
  void fillDecimals() {
    for (CryptoWalletToken t : inHistory()) {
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
