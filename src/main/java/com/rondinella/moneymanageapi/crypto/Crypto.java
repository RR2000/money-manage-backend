package com.rondinella.moneymanageapi.crypto;

import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import com.rondinella.moneymanageapi.networth.NetWorth;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The crypto of the user: holdings by source and asset, their value over time, cost, gains and income, and the files of
 * the exchanges merged in (only the rows not there yet are added); the watch-only wallets count from their first
 * reading ({@link CryptoWallets}). Prices: {@link CryptoPrices}.
 */
@Slf4j
@Service
public class Crypto {

  public record Point(LocalDate date, BigDecimal value) {
  }

  public record Overview(String currency, LocalDate today, CryptoPortfolio.Totals totals,
                         List<CryptoPortfolio.Holding> holdings, List<Point> history, List<String> sources,
                         CryptoPrices.Status prices, List<CryptoPortfolio.Account> accounts,
                         List<DefiPositions.Position> defi) {
  }

  /** what a file has: rows by kind, how many are there already and how many are new; the span of the new ones */
  public record ImportResult(boolean dryRun, String source, int rows, int existing, int fresh,
                             Map<String, Integer> byKind, LocalDate firstFresh, LocalDate lastFresh, int added) {
  }

  /** what NetWorth needs to value the crypto of every day without reading it again */
  public record Snapshot(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices) {

    public BigDecimal valueOn(LocalDate day) {
      return movements.isEmpty() ? BigDecimal.ZERO : CryptoPortfolio.valueOn(movements, prices, day);
    }

    /** the value of many days, the same as {@link #valueOn} but without making the walk ready again for each day */
    public java.util.function.Function<LocalDate, BigDecimal> valuer() {
      if (movements.isEmpty()) {
        return day -> BigDecimal.ZERO;
      }
      CryptoPortfolio.Valuer valuer = new CryptoPortfolio.Valuer(movements, prices);
      return valuer::valueOn;
    }

    public LocalDate firstDay() {
      return movements.stream().map(CryptoMovement::getDay).min(Comparator.naturalOrder()).orElse(null);
    }
  }

  private final CryptoMovementRepository movements;
  private final CryptoPrices prices;
  private final CryptoHistory history;
  private final Map<String, CryptoImporter> importers;
  private final CryptoWallets wallets;
  private final ImportLog importLog;

  public Crypto(CryptoMovementRepository movements, CryptoPrices prices, CryptoHistory history,
                List<CryptoImporter> importers, CryptoWallets wallets, ImportLog log) {
    this.importLog = log;
    this.movements = movements;
    this.prices = prices;
    this.history = history;
    this.wallets = wallets;
    this.importers = importers.stream().collect(Collectors.toMap(CryptoImporter::source, i -> i));
  }

  /** the stored movements, and the readings of the watch-only wallets as movements of their own sources */
  @Transactional(readOnly = true)
  public Snapshot snapshot() {
    return snapshot(wallets.defiByDefault());
  }

  /** the same, the wallets' DeFi positions apart ({@code defi}) or not */
  @Transactional(readOnly = true)
  public Snapshot snapshot(boolean defi) {
    List<CryptoMovement> all = new ArrayList<>(movements.findAll());
    Set<String> exchangeAssets = all.stream().map(CryptoMovement::getAsset).collect(Collectors.toSet());
    all.addAll(wallets.movements(all, defi));
    Set<String> assets = all.stream().map(CryptoMovement::getAsset).collect(Collectors.toSet());
    // the aliases of the wallet tokens (BTCB as BTC, WBNB as BNB) and the quotes of the own swaps
    assets.addAll(WalletPrices.ALIASES.values());
    assets.addAll(List.of("BUSD", "USDT", "USDC"));
    Map<String, NavigableMap<LocalDate, BigDecimal>> stored = new HashMap<>(prices.prices(assets));
    // the wallet tokens no exchange holds: a price for every past day, never from a later day
    stored.putAll(wallets.prices(stored, exchangeAssets, LocalDate.now(java.time.ZoneId.of("Europe/Rome"))));
    // the swaps in the wallets realise their gain at the prices of their day
    WalletPrices.valueSwaps(all, new CryptoPortfolio.Pricer(all, stored), BscBalances.CHAIN + " ");
    return new Snapshot(all, stored);
  }

  /**
   * what each token of the wallets made ({@link TokenPerformance}), the realised gain taken from the portfolio walk where
   * it has the token: units that came into a wallet without a swap (from an exchange, another wallet) carry their cost
   */
  @Transactional(readOnly = true)
  public TokenPerformance.Result walletPerformance(LocalDate today) {
    return walletPerformance(today, null);
  }

  /** the same; {@code defi}: the DeFi positions apart or not (null: as the server is set) */
  @Transactional(readOnly = true)
  public TokenPerformance.Result walletPerformance(LocalDate today, Boolean defi) {
    boolean d = defi == null ? wallets.defiByDefault() : defi;
    TokenPerformance.Result r = wallets.performance(today, d);
    Snapshot s = snapshot(d);
    Map<String, BigDecimal> byAsset = new HashMap<>();
    for (CryptoPortfolio.Sale sale : CryptoPortfolio.sales(s.movements(), s.prices(), today)) {
      if (sale.source().startsWith(BscBalances.CHAIN + " ")) {
        byAsset.merge(sale.asset(), sale.gain(), BigDecimal::add);
      }
    }
    Map<String, BigDecimal> byContract = new HashMap<>();
    wallets.assetNames().forEach((contract, asset) -> {
      if (byAsset.containsKey(asset)) {
        byContract.put(contract, byAsset.get(asset));
      }
    });
    return TokenPerformance.withWalkedGains(r, byContract);
  }

  @Transactional(readOnly = true)
  public Overview overview(LocalDate today) {
    return overview(today, null);
  }

  /** the same; {@code defi}: the DeFi positions apart or not (null: as the server is set) */
  @Transactional(readOnly = true)
  public Overview overview(LocalDate today, Boolean defi) {
    Snapshot s = snapshot(defi == null ? wallets.defiByDefault() : defi);
    List<CryptoPortfolio.Holding> holdings = CryptoPortfolio.holdings(s.movements(), s.prices(), today);
    List<Point> history = new ArrayList<>();
    LocalDate first = s.firstDay();
    if (first != null) {
      LocalDate from = first.isBefore(today.minusYears(10)) ? today.minusYears(10) : first;
      java.util.function.Function<LocalDate, BigDecimal> value = s.valuer();
      for (LocalDate day : NetWorth.days(from, today)) {
        history.add(new Point(day, value.apply(day)));
      }
    }
    List<String> sources = s.movements().stream().map(CryptoMovement::getSource).distinct().sorted().toList();
    Map<String, CryptoAddress> book = wallets.addressBook();
    List<DefiPositions.Position> positions = CryptoPortfolio.positions(s.movements(), s.prices(), today).stream()
        .map(p -> {
          CryptoAddress a = book.get(p.contract());
          return a == null ? p : new DefiPositions.Position(p.contract(), a.getKind() == null ? null : a.getKind().name(),
              a.getName(), a.getSymbol(), p.first(), p.last(), p.cost(), p.returned(), p.realised(), p.state(),
              p.assetsIn(), p.assetsOut(), p.sends(), p.returns());
        }).toList();
    return new Overview("EUR", today, CryptoPortfolio.totals(s.movements(), s.prices(), holdings, today), holdings, history, sources,
        prices.status(),
        CryptoPortfolio.accounts(s.movements(), s.prices(), today), positions);
  }

  /** the file of {@code source} merged in: a dry run (the default) only counts; otherwise the new rows are added */
  @Transactional
  public ImportResult importFile(String source, MultipartFile file, boolean dryRun) {
    String key = source == null || source.isBlank() ? RevolutCryptoImporter.SOURCE : source.strip().toUpperCase(Locale.ROOT);
    CryptoImporter importer = importers.get(key);
    if (importer == null) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "CRYPTO_SOURCE", "CRYPTO_SOURCE");
    }
    List<CryptoMovement> rows;
    try {
      rows = importer.read(new String(file.getBytes(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILE_UNREADABLE", "Cannot read the " + key + " file: " + e.getMessage(),
          Map.of("bank", key), e);
    }
    Set<String> there = new HashSet<>(movements.findKeys());
    List<CryptoMovement> fresh = rows.stream().filter(m -> !there.contains(m.getKey())).toList();
    Map<String, Integer> byKind = new TreeMap<>();
    rows.forEach(m -> byKind.merge(m.getKind().name(), 1, Integer::sum));
    int added = 0;
    if (!dryRun) {
      // the rows already there get the time of their trade when the file has it (imported before it was kept)
      Set<String> withoutTime = new HashSet<>(movements.findKeysWithoutTime());
      int timed = 0;
      for (CryptoMovement m : rows) {
        if (m.getTradedAt() != null && withoutTime.contains(m.getKey())) {
          timed += movements.setTradedAt(m.getKey(), m.getTradedAt());
        }
      }
      if (timed > 0) {
        log.info("Crypto import: the time of the trade set on {} rows already there", timed);
      }
    }
    if (!dryRun && !fresh.isEmpty()) {
      movements.saveAllAndFlush(fresh);
      prices.register(fresh.stream().map(CryptoMovement::getAsset).collect(Collectors.toSet()));
      // the past prices from the first day of each asset (the daily source has only the last year)
      Map<String, LocalDate> firstDays = new TreeMap<>();
      fresh.forEach(m -> firstDays.merge(m.getAsset(), m.getDay(), (a, b) -> a.isBefore(b) ? a : b));
      // after the commit: before it, the prices thread would not see the assets just registered
      if (TransactionSynchronizationManager.isSynchronizationActive()) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            prices.refreshInBackground();
            history.backfillInBackground(firstDays);
          }
        });
      } else {
        prices.refreshInBackground();
        history.backfillInBackground(firstDays);
      }
      added = fresh.size();
    }
    if (!dryRun) {
      importLog.record((BinanceCryptoImporter.SOURCE.equals(key) ? ImportKind.BINANCE : ImportKind.REVOLUT_CRYPTO).name(),
          List.of(file.getOriginalFilename() == null ? "" : file.getOriginalFilename()), null, added,
          rows.size() - fresh.size(), null, true, "source " + key);
    }
    return new ImportResult(dryRun, key, rows.size(), rows.size() - fresh.size(), fresh.size(), byKind,
        fresh.stream().map(CryptoMovement::getDay).min(Comparator.naturalOrder()).orElse(null),
        fresh.stream().map(CryptoMovement::getDay).max(Comparator.naturalOrder()).orElse(null), added);
  }
}
