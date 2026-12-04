package com.rondinella.moneymanageapi.networth;

import com.rondinella.moneymanageapi.assets.Assets;
import com.rondinella.moneymanageapi.assets.Debt;
import com.rondinella.moneymanageapi.assets.DebtRepository;
import com.rondinella.moneymanageapi.assets.OtherAsset;
import com.rondinella.moneymanageapi.assets.OtherAssetRepository;
import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.banktransactions.DailyBalance;
import com.rondinella.moneymanageapi.banktransactions.DailyBalanceRepository;
import com.rondinella.moneymanageapi.brokertransactions.BrokerTransactionRepository;
import com.rondinella.moneymanageapi.brokertransactions.BrokerTransactionService;
import com.rondinella.moneymanageapi.common.Utils;
import com.rondinella.moneymanageapi.common.dtos.GraphPointsDto;
import com.rondinella.moneymanageapi.realestate.RealEstate;
import com.rondinella.moneymanageapi.realestate.RealEstateRepository;
import com.rondinella.moneymanageapi.realestate.RealEstateService;
import com.rondinella.moneymanageapi.realestate.RealEstateTimeline;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The net worth of the user over time: cash (the balances of the accounts), investments (the worth of the portfolio),
 * real estate, other assets and debts, at the end of every month and today. Only euro: accounts, real estate, other
 * accounts in another currency are converted to euro with the ECB rate of each day (FxRates); accounts in a currency
 * without a rate, and assets and debts in another currency, are left out of the total and counted apart.
 * Real estate counts from its purchase date on with the value of its timeline that day, a step function, times the
 * share owned ({@link RealEstateTimeline}); another asset from the day of its estimate on (on every day without
 * one), a debt with what is left today on every day: its past is not rebuilt (see {@link Assets}). The taxes owed on
 * realised gains are debts too, from the sale to their payment (see Taxes); the latent taxes of what is held are not
 * (they are shown apart, for information).
 */
@Service
public class NetWorth {

  public static final String CURRENCY = "EUR";
  /** the column of {@link BrokerTransactionService#worthGraph} with the worth of the whole portfolio */
  static final String TOTAL_WORTH = "Total Worth";
  /** days of the change shown next to today's net worth */
  static final int CHANGE_DAYS = 30;

  /**
   * The parts of the net worth on one day; debts are negative; {@code pension}: the pension funds (owned, but locked
   * until their access age: FIRE does not count them before). {@code realTotal}: the total in euro of today (the real
   * Italian inflation from that month to the newest one, see Inflation), {@code realFactor} what turns an amount of
   * that day into euro of today. Two parts of the parts, for the chart of the composition: {@code savings}, in
   * {@code cash}, the balances of the rebuilt savings accounts (a deposit the bank does not share, see
   * DerivedAccounts); {@code credits}, in {@code otherAssets}, the money lent that comes back (RECEIVABLE).
   */
  public record Point(LocalDate date, BigDecimal cash, BigDecimal investments, BigDecimal realEstate,
                      BigDecimal otherAssets, BigDecimal pension, BigDecimal crypto, BigDecimal debts, BigDecimal total,
                      BigDecimal realTotal, BigDecimal savings, BigDecimal credits, BigDecimal realFactor) {
  }

  /** What is not in the total because it is not in euro: how many of each, and their currencies. */
  public record Excluded(int accounts, int realEstates, int otherAssets, int debts, List<String> currencies) {
  }

  /**
   * {@code points}: from {@code from}, the end of every month, and today (oldest first); {@code today} and
   * {@code before} (30 days ago) for the change; {@code accounts}, {@code realEstates}, {@code otherAssets},
   * {@code debts}: how many are in the total.
   */
  public record Answer(String currency, LocalDate from, Point today, Point before, List<Point> points, int accounts,
                       int realEstates, int otherAssets, int debts, int instruments, Excluded excluded,
                       TaxesToday taxes) {
  }

  /**
   * The taxes of today: the open liabilities on realised gains (in the debts) and what they add up to ({@code owed});
   * the latent taxes of what is held, and the total net of them ({@code netOfLatent}), for information only.
   */
  public record TaxesToday(List<com.rondinella.moneymanageapi.taxes.TaxRules.Liability> open, BigDecimal owed,
                           com.rondinella.moneymanageapi.taxes.Taxes.Latent latent, BigDecimal netOfLatent) {
  }

  /**
   * what is in the total besides accounts and investments; {@code cryptoValue}: the crypto of a day, made ready once for
   * all the days
   */
  private record Owned(List<RealEstate> estates, Map<Long, RealEstateTimeline> timelines, List<OtherAsset> others,
                       List<Debt> debts, List<NavigableMap<LocalDate, BigDecimal>> pensions, Map<Long, Debt> debtsById,
                       com.rondinella.moneymanageapi.crypto.Crypto.Snapshot crypto,
                       java.util.function.Function<LocalDate, BigDecimal> cryptoValue,
                       Map<Long, NavigableMap<LocalDate, com.rondinella.moneymanageapi.assets.CreditMovements.Sums>> credits,
                       com.rondinella.moneymanageapi.taxes.TaxRules.Ledger taxes) {
  }

  private final DailyBalanceRepository dailyBalances;
  private final BankTransactionRepository transactions;
  private final BrokerTransactionRepository brokerTransactions;
  private final BrokerTransactionService broker;
  private final RealEstateRepository realEstates;
  private final RealEstateService realEstateService;
  private final OtherAssetRepository otherAssets;
  private final DebtRepository debts;
  private final com.rondinella.moneymanageapi.inflation.Inflation inflation;
  private final com.rondinella.moneymanageapi.pension.PensionFunds pensionFunds;
  private final com.rondinella.moneymanageapi.crypto.Crypto crypto;
  private final com.rondinella.moneymanageapi.assets.Assets assets;
  private final com.rondinella.moneymanageapi.fx.FxRates rates;
  private final com.rondinella.moneymanageapi.taxes.Taxes taxes;
  private final com.rondinella.moneymanageapi.savings.DerivedAccountRepository savingsAccounts;

  public NetWorth(DailyBalanceRepository dailyBalances, BankTransactionRepository transactions,
                  BrokerTransactionRepository brokerTransactions, BrokerTransactionService broker,
                  RealEstateRepository realEstates, RealEstateService realEstateService,
                  OtherAssetRepository otherAssets, DebtRepository debts,
                  com.rondinella.moneymanageapi.inflation.Inflation inflation,
                  com.rondinella.moneymanageapi.pension.PensionFunds pensionFunds,
                  @org.springframework.context.annotation.Lazy com.rondinella.moneymanageapi.crypto.Crypto crypto,
                  @org.springframework.context.annotation.Lazy com.rondinella.moneymanageapi.assets.Assets assets,
                  com.rondinella.moneymanageapi.fx.FxRates rates,
                  @org.springframework.context.annotation.Lazy com.rondinella.moneymanageapi.taxes.Taxes taxes,
                  com.rondinella.moneymanageapi.savings.DerivedAccountRepository savingsAccounts) {
    this.savingsAccounts = savingsAccounts;
    this.rates = rates;
    this.taxes = taxes;
    this.assets = assets;
    this.inflation = inflation;
    this.pensionFunds = pensionFunds;
    this.crypto = crypto;
    this.dailyBalances = dailyBalances;
    this.transactions = transactions;
    this.brokerTransactions = brokerTransactions;
    this.broker = broker;
    this.realEstates = realEstates;
    this.realEstateService = realEstateService;
    this.otherAssets = otherAssets;
    this.debts = debts;
  }

  /**
   * How long each step of {@link #compute} took, in milliseconds, in the order they ran: for the Server-Timing header,
   * so that a slow chart can be measured from outside.
   */
  public static final class Timings {
    private final Map<String, Long> steps = new java.util.LinkedHashMap<>();
    private long last = System.nanoTime();

    void mark(String step) {
      long now = System.nanoTime();
      steps.merge(step, (now - last) / 1_000_000, Long::sum);
      last = now;
    }

    /** {@code cash;dur=12, crypto;dur=340, ...} */
    public String header() {
      return String.join(", ", steps.entrySet().stream().map(e -> e.getKey() + ";dur=" + e.getValue()).toList());
    }
  }

  /** From {@code from} (null: the first day with data) to {@code today}. */
  public Answer compute(LocalDate from, LocalDate today) {
    return compute(from, today, new Timings());
  }

  /** the same, each step timed in {@code timings} */
  public Answer compute(LocalDate from, LocalDate today, Timings timings) {
    // the balances of every account by day, and the currency of each (the most used)
    Map<String, NavigableMap<LocalDate, BigDecimal>> balances = new HashMap<>();
    for (DailyBalance b : dailyBalances.findAllByOrderByAccountAscDateAsc()) {
      if (b.getBalance() != null) {
        balances.computeIfAbsent(b.getAccount(), k -> new TreeMap<>()).put(b.getDate(), b.getBalance());
      }
    }
    Map<String, String> currencies = new HashMap<>();
    for (Object[] row : transactions.countByAccountAndCurrency()) {
      currencies.putIfAbsent((String) row[0], (String) row[1]);
    }
    Set<String> otherCurrencies = new TreeSet<>();
    List<Cash> cash = new ArrayList<>();
    com.rondinella.moneymanageapi.fx.FxRates.Table fx = rates.table();
    int accounts = 0;
    int excludedAccounts = 0;
    Set<String> savings = new HashSet<>();
    savingsAccounts.findAll().forEach(d -> savings.add(d.getName()));
    for (String account : Stream.concat(transactions.findDistinctAccounts().stream(), balances.keySet().stream())
        .distinct().toList()) {
      String currency = currencies.getOrDefault(account, CURRENCY);
      if (fx.knows(currency)) {
        accounts++;
        cash.add(new Cash(currency.toUpperCase(), balances.getOrDefault(account, new TreeMap<>()), fx,
            savings.contains(account)));
      } else {
        excludedAccounts++;
        otherCurrencies.add(currency.toUpperCase());
      }
    }

    timings.mark("cash");
    List<RealEstate> estates = new ArrayList<>();
    int excludedEstates = 0;
    for (RealEstate estate : realEstates.findAll()) {
      String currency = Assets.currencyOf(estate.getCurrency());
      if (CURRENCY.equals(currency)) {
        estates.add(estate);
      } else {
        excludedEstates++;
        otherCurrencies.add(currency);
      }
    }
    List<OtherAsset> others = new ArrayList<>();
    int excludedOthers = 0;
    for (OtherAsset asset : otherAssets.findAll()) {
      String currency = Assets.currencyOf(asset.getCurrency());
      if (CURRENCY.equals(currency)) {
        others.add(asset);
      } else {
        excludedOthers++;
        otherCurrencies.add(currency);
      }
    }
    List<Debt> owed = new ArrayList<>();
    int excludedDebts = 0;
    for (Debt debt : debts.findAll()) {
      String currency = Assets.currencyOf(debt.getCurrency());
      if (CURRENCY.equals(currency)) {
        owed.add(debt);
      } else {
        excludedDebts++;
        otherCurrencies.add(currency);
      }
    }
    Map<Long, RealEstateTimeline> timelines = realEstateService.timelines();
    List<NavigableMap<LocalDate, BigDecimal>> pensions = pensionFunds.euroTimelines();
    Map<Long, Debt> debtsById = new HashMap<>();
    debts.findAll().forEach(d -> debtsById.put(d.getId(), d));
    timings.mark("assets");
    com.rondinella.moneymanageapi.crypto.Crypto.Snapshot coins = crypto.snapshot();
    java.util.function.Function<LocalDate, BigDecimal> coinValue = coins.valuer();
    timings.mark("crypto");
    Map<Long, NavigableMap<LocalDate, com.rondinella.moneymanageapi.assets.CreditMovements.Sums>> credits = assets.credits();
    timings.mark("assets");
    com.rondinella.moneymanageapi.taxes.TaxRules.Ledger ledger = taxes.ledger(coins, today);
    timings.mark("taxes");
    Owned owned = new Owned(estates, timelines, others, owed, pensions, debtsById, coins, coinValue, credits, ledger);

    LocalDate start = from != null ? from : firstDay(owned, today);
    if (start.isAfter(today)) {
      start = today;
    }
    if (start.isBefore(today.minusYears(Utils.MAX_YEARS))) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "FROM_TOO_OLD");
    }
    LocalDate before = today.minusDays(CHANGE_DAYS);
    int instruments = brokerTransactions.findDistinctIsin().size();
    NavigableMap<LocalDate, BigDecimal> worth = instruments == 0 ? new TreeMap<>()
        : investments(start.isBefore(before) ? start : before, today);
    timings.mark("investments");

    List<Point> points = new ArrayList<>();
    for (LocalDate day : days(start, today)) {
      points.add(real(point(day, cash, worth, owned), today));
    }
    Point beforePoint = real(point(before, cash, worth, owned), today);
    timings.mark("points");
    Point now = points.getLast();
    com.rondinella.moneymanageapi.taxes.Taxes.Latent latent = taxes.latent(coins, today);
    TaxesToday taxesToday = new TaxesToday(owned.taxes().open(), owned.taxes().owedOn(today), latent,
        now.total().subtract(latent.total()));
    timings.mark("taxes");
    return new Answer(CURRENCY, start, now, beforePoint, points, accounts,
        estates.size(), others.size(), owed.size(), instruments,
        new Excluded(excludedAccounts, excludedEstates, excludedOthers, excludedDebts, List.copyOf(otherCurrencies)),
        taxesToday);
  }

  /** {@code from}, the last day of every month after it and before today, and today */
  public static List<LocalDate> days(LocalDate from, LocalDate today) {
    List<LocalDate> days = new ArrayList<>();
    days.add(from);
    for (LocalDate end = YearMonth.from(from).atEndOfMonth(); end.isBefore(today);
         end = YearMonth.from(end).plusMonths(1).atEndOfMonth()) {
      if (end.isAfter(from)) {
        days.add(end);
      }
    }
    if (today.isAfter(from)) {
      days.add(today);
    }
    return days;
  }

  /** the point with its total in euro of {@code today}'s month */
  private Point real(Point p, LocalDate today) {
    double factor = inflation.factor(java.time.YearMonth.from(p.date()), java.time.YearMonth.from(today));
    return new Point(p.date(), p.cash(), p.investments(), p.realEstate(), p.otherAssets(), p.pension(), p.crypto(),
        p.debts(), p.total(),
        p.total().multiply(BigDecimal.valueOf(factor)).setScale(2, java.math.RoundingMode.HALF_UP), p.savings(),
        p.credits(), BigDecimal.valueOf(factor).setScale(6, java.math.RoundingMode.HALF_UP));
  }

  /**
   * the balances of an account by day in its currency, and the rates to turn them into euro; {@code savings}: a rebuilt
   * savings account
   */
  private record Cash(String currency, NavigableMap<LocalDate, BigDecimal> balances,
                      com.rondinella.moneymanageapi.fx.FxRates.Table fx, boolean savings) {

    BigDecimal euroOn(LocalDate day) {
      Map.Entry<LocalDate, BigDecimal> last = balances.floorEntry(day);
      if (last == null) {
        return null;
      }
      return CURRENCY.equals(currency) ? last.getValue() : fx.toEuro(last.getValue(), currency, day);
    }
  }

  private static Point point(LocalDate day, List<Cash> cash, NavigableMap<LocalDate, BigDecimal> worth, Owned owned) {
    BigDecimal money = BigDecimal.ZERO;
    BigDecimal saved = BigDecimal.ZERO;
    for (Cash account : cash) {
      BigDecimal value = account.euroOn(day);
      if (value != null) {
        money = money.add(value);
        if (account.savings()) {
          saved = saved.add(value);
        }
      }
    }
    Map.Entry<LocalDate, BigDecimal> invested = worth.floorEntry(day);
    BigDecimal investments = invested == null ? BigDecimal.ZERO : invested.getValue();
    BigDecimal property = BigDecimal.ZERO;
    for (RealEstate estate : owned.estates()) {
      RealEstateTimeline timeline = owned.timelines().get(estate.getId());
      BigDecimal value = timeline == null ? null : timeline.ownedValueOn(day);
      if (value != null) {
        property = property.add(value);
      }
    }
    BigDecimal things = BigDecimal.ZERO;
    BigDecimal lent = BigDecimal.ZERO;
    for (OtherAsset asset : owned.others()) {
      BigDecimal value = com.rondinella.moneymanageapi.assets.Schedule.valueOn(asset, owned.debtsById(), owned.credits(),
          day);
      if (value != null) {
        things = things.add(value);
        if ("RECEIVABLE".equals(asset.getKind())) {
          lent = lent.add(value);
        }
      }
    }
    BigDecimal pension = BigDecimal.ZERO;
    for (NavigableMap<LocalDate, BigDecimal> fund : owned.pensions()) {
      Map.Entry<LocalDate, BigDecimal> last = fund.floorEntry(day);
      if (last != null) {
        pension = pension.add(last.getValue());
      }
    }
    // what is left on that day by the plan of an instalment loan; otherwise today's, also on the days before (the
    // past of such a debt is not known)
    BigDecimal debts = BigDecimal.ZERO;
    for (Debt debt : owned.debts()) {
      debts = debts.subtract(com.rondinella.moneymanageapi.assets.Schedule.balance(debt, day));
    }
    // the taxes on the gains realised by then, until they are paid
    debts = debts.subtract(owned.taxes().owedOn(day));
    BigDecimal coins = owned.cryptoValue().apply(day);
    BigDecimal total = money.add(investments).add(property).add(things).add(pension).add(coins).add(debts);
    return new Point(day, money, investments, property, things, pension, coins, debts, total, total, saved, lent,
        BigDecimal.ONE);
  }

  /**
   * The worth of the portfolio by price date, from a while before {@code from} (prices can be weekly or monthly: the
   * last one before a day is its value).
   */
  private NavigableMap<LocalDate, BigDecimal> investments(LocalDate from, LocalDate today) {
    LocalDate start = from.minusMonths(3);
    if (start.isBefore(today.minusYears(Utils.MAX_YEARS))) {
      start = today.minusYears(Utils.MAX_YEARS);
    }
    GraphPointsDto graph = broker.worthGraph(Timestamp.valueOf(start.atStartOfDay()),
        Timestamp.valueOf(today.plusDays(1).atStartOfDay()));
    NavigableMap<LocalDate, BigDecimal> worth = new TreeMap<>();
    Map<String, BigDecimal> total = graph.getGraph(TOTAL_WORTH);
    if (total != null) {
      total.forEach((day, value) -> {
        if (value != null) {
          worth.put(LocalDate.parse(day), value);
        }
      });
    }
    return worth;
  }

  /** the first day with a balance, an investment, a property or an estimate of another asset; today when there is nothing */
  private LocalDate firstDay(Owned owned, LocalDate today) {
    LocalDate first = today;
    LocalDate balance = dailyBalances.findFirstDate();
    if (balance != null && balance.isBefore(first)) {
      first = balance;
    }
    Timestamp bought = brokerTransactions.findFirstDatetime();
    if (bought != null && bought.toLocalDateTime().toLocalDate().isBefore(first)) {
      first = bought.toLocalDateTime().toLocalDate();
    }
    for (RealEstate estate : owned.estates()) {
      if (estate.getPurchaseDate() != null && estate.getPurchaseDate().isBefore(first)) {
        first = estate.getPurchaseDate();
      }
    }
    for (OtherAsset asset : owned.others()) {
      if (asset.getValuedOn() != null && asset.getValuedOn().isBefore(first)) {
        first = asset.getValuedOn();
      }
    }
    for (NavigableMap<LocalDate, BigDecimal> fund : owned.pensions()) {
      if (fund.firstKey().isBefore(first)) {
        first = fund.firstKey();
      }
    }
    LocalDate coins = owned.crypto().firstDay();
    if (coins != null && coins.isBefore(first)) {
      first = coins;
    }
    return first.isBefore(today.minusYears(Utils.MAX_YEARS)) ? today.minusYears(Utils.MAX_YEARS) : first;
  }
}
