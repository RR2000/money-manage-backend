package com.rondinella.moneymanageapi.fire;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.categories.Category;
import com.rondinella.moneymanageapi.categories.CategoryRepository;
import com.rondinella.moneymanageapi.categories.FixedCosts;
import com.rondinella.moneymanageapi.inflation.Inflation;
import com.rondinella.moneymanageapi.investments.Portfolio;
import com.rondinella.moneymanageapi.networth.NetWorth;
import com.rondinella.moneymanageapi.planned.PlannedExpenses;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * FIRE: when the investable money can pay the expenses for good (financial independence), from the real data.
 * <ul>
 *   <li>Expenses a year = the fixed costs (FixedCosts, a year) + the variable spending: money out of the last 12 or 24
 *   months, without the fixed categories (already counted), internal transfers, rebuilt rows and what the user leaves
 *   out (categories such as investments, one-off movements such as a renovation), a year. The user can write the
 *   expenses expected in FI instead. Plus the planned expenses (PlannedExpenses: a car, a roof, every N years), a year
 *   in euro of today, a separate part ({@code plannedYearly}) that stays after FI too; they are future costs, not
 *   movements, so nothing is added to or taken from the movement-based numbers. Also: fixed costs planned (the expected amount of every coming cost, a year) against
 *   paid (the last months, a year), to see whether the fixed costs are realistic.</li>
 *   <li>FI number = expenses / safe withdrawal rate (3.5% by default; 3, 3.5 and 4 shown). Taxes: 26% on the gain part
 *   of what is withdrawn from the investments: gross = net / (1 - 0.26 x gain share), the gain share from the cost
 *   basis, growing with the projection.</li>
 *   <li>Investable = investments + cash; the home is out by default (no rent needed is already in the expenses), real
 *   estate, other assets and debts by choice (the taxes owed on realised gains are debts, see Taxes).</li>
 *   <li>Saving: the monthly amount saved and invested (the PAC, 1000 by default), optionally growing every year; the
 *   actual saving of the last 12 months (cash change + net purchases) is shown.</li>
 *   <li>Returns: REAL, three scenarios (2 / 4 / 5.5% by default, long-run assumptions for an equity-heavy global
 *   portfolio); the historical XIRR, nominal and real, only for reference.</li>
 *   <li>State pension (INPS), optional: from its age the expenses to cover fall by it; before, a bridge (the pension
 *   part of the expenses for the years until then) is added to the FI number.</li>
 *   <li>Everything in euro of today; month by month, at most {@link #MAX_YEARS} years.</li>
 * </ul>
 */
@Service
public class Fire {

  static final int MAX_YEARS = 60;
  static final double TAX = 0.26;
  static final BigDecimal DEFAULT_SAVING = new BigDecimal("1000");
  static final BigDecimal[] SWR_SHOWN = {new BigDecimal("3.00"), new BigDecimal("3.50"), new BigDecimal("4.00")};

  public record Settings(LocalDate birthDate, BigDecimal expectedExpenses, Integer months, BigDecimal withdrawalRate,
                         BigDecimal monthlySaving, BigDecimal savingIncrease, BigDecimal ratePrudent,
                         BigDecimal rateBase, BigDecimal rateOptimistic, Boolean includeRealEstate,
                         Boolean includeOtherAssets, Boolean includeDebts, List<Long> excludedCategories,
                         List<Long> excludedMovements, BigDecimal pensionMonthly, Integer pensionAge) {
  }

  /** variable spending of one category (null: without category), a year */
  public record CategorySpend(Long categoryId, String category, BigDecimal yearly, boolean excluded) {
  }

  /** a fixed category: planned (its coming costs, a year) against paid (the last months, a year) */
  public record FixedCheck(long categoryId, String category, BigDecimal planned, BigDecimal paid) {
  }

  /** {@code computedExpenses} = fixedYearly + variableYearly + plannedYearly */
  public record Facts(int months, BigDecimal fixedYearly, BigDecimal variableYearly, BigDecimal plannedYearly,
                      BigDecimal computedExpenses,
                      List<CategorySpend> variableByCategory, List<FixedCheck> fixedCheck, BigDecimal investments,
                      BigDecimal cash, BigDecimal realEstate, BigDecimal otherAssets, BigDecimal debts,
                      BigDecimal investable, Double gainShare, BigDecimal actualMonthlySaving, Double historicalXirr,
                      Double historicalRealXirr, Inflation.Info inflation, PensionPot pensionFund,
                      BigDecimal liquidOtherAssets) {
  }

  public record Scenario(String key, BigDecimal rate, String fiMonth, Integer age, BigDecimal fiNumber) {
  }

  public record Lever(String key, String fiMonth, Integer age) {
  }

  public record SwrNumber(BigDecimal rate, BigDecimal fiNumber) {
  }

  /**
   * {@code expenses}: used (expected or computed); {@code fiNumber}: today, at the chosen rate; the chart: one point a
   * year, the three scenarios and the FI number of the base one (it moves with the gain share and the pension).
   */
  public record Result(BigDecimal expenses, BigDecimal fiNumber, List<SwrNumber> fiNumbers, List<Scenario> scenarios,
                       List<Lever> levers, List<String> labels, List<BigDecimal> prudent, List<BigDecimal> base,
                       List<BigDecimal> optimistic, List<BigDecimal> target) {
  }

  public record Answer(Settings settings, Facts facts, Result result) {
  }

  private final FireSettingsRepository settings;
  private final FixedCosts fixedCosts;
  private final Portfolio portfolio;
  private final NetWorth netWorth;
  private final Inflation inflation;
  private final CategoryRepository categories;
  private final EntityManager em;
  private final com.rondinella.moneymanageapi.pension.PensionFunds pensionFunds;
  private final com.rondinella.moneymanageapi.assets.Assets assets;
  private final com.rondinella.moneymanageapi.fx.FxRates rates;
  private final PlannedExpenses plannedExpenses;

  public Fire(FireSettingsRepository settings, FixedCosts fixedCosts, Portfolio portfolio, NetWorth netWorth,
              Inflation inflation, CategoryRepository categories, EntityManager em,
              com.rondinella.moneymanageapi.pension.PensionFunds pensionFunds,
              com.rondinella.moneymanageapi.assets.Assets assets, com.rondinella.moneymanageapi.fx.FxRates rates,
              PlannedExpenses plannedExpenses) {
    this.rates = rates;
    this.plannedExpenses = plannedExpenses;
    this.pensionFunds = pensionFunds;
    this.assets = assets;
    this.settings = settings;
    this.fixedCosts = fixedCosts;
    this.portfolio = portfolio;
    this.netWorth = netWorth;
    this.inflation = inflation;
    this.categories = categories;
    this.em = em;
  }

  @Transactional(readOnly = true)
  public Answer get(LocalDate today) {
    Settings s = view(stored());
    return answer(s, today);
  }

  /** what if: the numbers with these settings, nothing saved */
  @Transactional(readOnly = true)
  public Answer preview(Settings request, LocalDate today) {
    FireSettings f = stored();
    apply(f, request);
    return answer(view(f), today);
  }

  @Transactional
  public Answer save(Settings request, LocalDate today) {
    FireSettings f = stored();
    apply(f, request);
    settings.save(f);
    return answer(view(f), today);
  }

  private FireSettings stored() {
    return settings.findById(1L).orElseGet(() -> {
      FireSettings f = new FireSettings();
      f.setId(1L);
      return f;
    });
  }

  private Answer answer(Settings s, LocalDate today) {
    Facts facts = facts(s, today);
    BigDecimal expenses = s.expectedExpenses() != null ? s.expectedExpenses() : facts.computedExpenses();
    Integer ageNow = s.birthDate() == null ? null : Period.between(s.birthDate(), today).getYears();
    Inputs in = new Inputs(YearMonth.from(today), s.birthDate(), facts.investable().doubleValue(),
        facts.investments().subtract(gain(facts)).doubleValue(), expenses.doubleValue(),
        s.withdrawalRate().doubleValue() / 100, saving(s).doubleValue(), s.savingIncrease().doubleValue() / 100,
        s.pensionMonthly() == null ? 0 : s.pensionMonthly().doubleValue() * 12,
        s.pensionAge() == null ? null : s.pensionAge(),
        facts.pensionFund() == null ? Pot.NONE : new Pot(facts.pensionFund().value().doubleValue(),
            facts.pensionFund().monthlyContribution().doubleValue(), facts.pensionFund().accessAge()));
    return new Answer(s, facts, project(in, s.ratePrudent(), s.rateBase(), s.rateOptimistic(), ageNow));
  }

  /** what the investments gained: value x gain share */
  private static BigDecimal gain(Facts f) {
    return f.gainShare() == null ? BigDecimal.ZERO
        : f.investments().multiply(BigDecimal.valueOf(f.gainShare())).setScale(2, RoundingMode.HALF_UP);
  }

  private static BigDecimal saving(Settings s) {
    return s.monthlySaving() != null ? s.monthlySaving() : DEFAULT_SAVING;
  }

  // --- the facts from the data ----------------------------------------------------------------------------------

  Facts facts(Settings s, LocalDate today) {
    int months = s.months() == null ? 12 : s.months();
    FixedCosts.Answer fixed = fixedCosts.of(today, 12);
    BigDecimal fixedYearly = fixed.yearly() == null ? BigDecimal.ZERO : fixed.yearly();
    Map<Long, BigDecimal> planned = new HashMap<>();
    for (FixedCosts.Upcoming u : fixed.upcoming()) {
      if (u.amount() != null && u.cadence() != FixedCosts.Cadence.UNKNOWN && FixedCosts.EURO.equals(u.currency())) {
        planned.merge(u.categoryId(), u.amount().multiply(BigDecimal.valueOf(12))
            .divide(BigDecimal.valueOf(months(u.cadence())), 2, RoundingMode.HALF_UP), BigDecimal::add);
      }
    }
    List<FixedCheck> check = fixed.categories().stream().map(c -> new FixedCheck(c.id(), c.name(),
        planned.getOrDefault(c.id(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP),
        c.yearly() == null ? BigDecimal.ZERO : c.yearly())).toList();

    Set<Long> fixedIds = categories.findAll().stream().filter(Category::isFixed).map(Category::getId)
        .collect(Collectors.toSet());
    Map<Long, String> names = categories.findAll().stream().collect(Collectors.toMap(Category::getId, Category::getName));
    Set<Long> excludedCategories = new HashSet<>(s.excludedCategories());
    Set<Long> excludedMovements = new HashSet<>(s.excludedMovements());
    List<BankTransaction> rows = em.createQuery("SELECT t FROM BankTransaction t WHERE t.amount < 0 "
            + "AND t.internalTransfer = false AND t.datetime >= :from AND t.datetime < :to", BankTransaction.class)
        .setParameter("from", Timestamp.valueOf(today.minusMonths(months).atStartOfDay()))
        .setParameter("to", Timestamp.valueOf(today.plusDays(1).atStartOfDay())).getResultList();
    Map<Long, BigDecimal> byCategory = new HashMap<>();
    BigDecimal variable = BigDecimal.ZERO;
    // money out in another currency: in euro at the ECB rate of its day (left out when the currency has no rate)
    com.rondinella.moneymanageapi.fx.FxRates.Table fx = rates.table();
    for (BankTransaction t : rows) {
      if (t.getSource() == BankTransaction.Source.DERIVED || (t.getCategoryId() != null && fixedIds.contains(t.getCategoryId()))
          || excludedMovements.contains(t.getId())) {
        continue;
      }
      BigDecimal out = t.getCurrency() == null || FixedCosts.EURO.equals(t.getCurrency()) ? t.getAmount().negate()
          : fx.toEuro(t.getAmount().negate(), t.getCurrency(), t.getDatetime().toLocalDateTime().toLocalDate());
      if (out == null) {
        continue;
      }
      Long key = t.getCategoryId() == null ? -1L : t.getCategoryId();
      byCategory.merge(key, out, BigDecimal::add);
      if (!excludedCategories.contains(key)) {
        variable = variable.add(out);
      }
    }
    BigDecimal toYear = BigDecimal.valueOf(12).divide(BigDecimal.valueOf(months), 8, RoundingMode.HALF_UP);
    List<CategorySpend> spend = byCategory.entrySet().stream()
        .map(e -> new CategorySpend(e.getKey() == -1L ? null : e.getKey(), e.getKey() == -1L ? null : names.get(e.getKey()),
            e.getValue().multiply(toYear).setScale(2, RoundingMode.HALF_UP), excludedCategories.contains(e.getKey())))
        .sorted(Comparator.comparing(CategorySpend::yearly).reversed()).toList();
    BigDecimal variableYearly = variable.multiply(toYear).setScale(2, RoundingMode.HALF_UP);
    BigDecimal plannedYearly = plannedExpenses.yearly(today);

    NetWorth.Answer worth = netWorth.compute(today.minusYears(1), today);
    NetWorth.Point now = worth.today();
    NetWorth.Point yearAgo = worth.points().isEmpty() ? now : worth.points().getFirst();
    Portfolio.Answer p = portfolio.compute(today);
    BigDecimal investments = p.totals().value();
    // crypto is investable money: it can be sold any day
    BigDecimal investable = investments.add(now.cash()).add(now.crypto());
    if (Boolean.TRUE.equals(s.includeRealEstate())) {
      investable = investable.add(now.realEstate());
    }
    // credits (money lent, coming back) and cash-like other assets are always investable; with the other assets they
    // are in those already
    BigDecimal liquidOthers = assets.liquidOthers(today);
    if (Boolean.TRUE.equals(s.includeOtherAssets())) {
      investable = investable.add(now.otherAssets());
    } else {
      investable = investable.add(liquidOthers);
    }
    if (!Boolean.FALSE.equals(s.includeDebts())) {
      investable = investable.add(now.debts());
    }
    // saved in the last year: the change of cash, plus the money put into investments, plus the change of what is owed
    // to the user (credits, money lent) less the change of what the user owes (debts): money borrowed and lent on is 0
    BigDecimal credits = liquidOthers.subtract(assets.liquidOthers(yearAgo.date()));
    BigDecimal owed = now.debts().subtract(yearAgo.debts());
    BigDecimal actualSaving = now.cash().subtract(yearAgo.cash()).add(p.performance().netInLastYear()).add(credits)
        .add(owed).divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
    return new Facts(months, fixedYearly, variableYearly, plannedYearly,
        fixedYearly.add(variableYearly).add(plannedYearly), spend, check, investments,
        now.cash(), now.realEstate(), now.otherAssets(), now.debts(), investable.max(BigDecimal.ZERO),
        p.totals().gainShare(), actualSaving, p.performance().xirr(), p.performance().realXirr(), inflation.info(),
        pensionPot(s, today), liquidOthers);
  }

  /** the pension funds as a locked pot; null when there is none */
  private PensionPot pensionPot(Settings s, LocalDate today) {
    com.rondinella.moneymanageapi.pension.PensionFunds.Locked locked = pensionFunds.locked(today);
    if (locked.funds() == 0) {
      return null;
    }
    int age = locked.accessAge() != null ? locked.accessAge()
        : s.pensionAge() != null ? s.pensionAge() : com.rondinella.moneymanageapi.pension.PensionFunds.DEFAULT_ACCESS_AGE;
    return new PensionPot(locked.value(), locked.monthlyContribution(), age, s.birthDate() != null);
  }

  private static int months(FixedCosts.Cadence c) {
    return switch (c) {
      case MONTHLY -> 1;
      case BIMONTHLY -> 2;
      case QUARTERLY -> 3;
      case SEMIANNUAL -> 6;
      case ANNUAL -> 12;
      case BIENNIAL -> 24;
      case QUADRENNIAL -> 48;
      case UNKNOWN -> 12;
    };
  }

  // --- the projection, without the database ---------------------------------------------------------------------

  /**
   * {@code start} the month of today; {@code investable} now, of which {@code basis} is cost (the rest is gain);
   * {@code expenses} a year; {@code swr} a fraction; {@code saving} a month, growing by {@code increase} a year;
   * {@code pension} a year from {@code pensionAge} (0: none). All in euro of today.
   */
  record Inputs(YearMonth start, LocalDate birthDate, double investable, double basis, double expenses, double swr,
                double saving, double increase, double pension, Integer pensionAge, Pot pot) {
  }

  /**
   * A locked pot (the pension funds): {@code value} now, {@code monthly} paid in until FI, available from
   * {@code accessAge} (needs the birth date); before, it is not money to live on.
   */
  record Pot(double value, double monthly, Integer accessAge) {
    static final Pot NONE = new Pot(0, 0, null);
  }

  /**
   * The pension funds for FIRE: their value today, what goes in a month until FI, the age they open at (given, or the
   * age of the state pension, or 67), and whether the birth date is there to know when that is.
   */
  public record PensionPot(BigDecimal value, BigDecimal monthlyContribution, int accessAge, boolean ageKnown) {
  }

  static Result project(Inputs in, BigDecimal prudent, BigDecimal base, BigDecimal optimistic, Integer ageNow) {
    BigDecimal expenses = money(in.expenses());
    BigDecimal fiNumber = money(target(in, 0, in.investable(), in.basis()));
    List<SwrNumber> numbers = Arrays.stream(SWR_SHOWN).map(r -> new SwrNumber(r,
        money(target(new Inputs(in.start(), in.birthDate(), in.investable(), in.basis(), in.expenses(),
            r.doubleValue() / 100, in.saving(), in.increase(), in.pension(), in.pensionAge(), in.pot()), 0,
            in.investable(), in.basis()))))
        .toList();
    String[] keys = {"PRUDENT", "BASE", "OPTIMISTIC"};
    BigDecimal[] rates = {prudent, base, optimistic};
    List<Scenario> scenarios = new ArrayList<>();
    List<List<BigDecimal>> lines = new ArrayList<>();
    List<BigDecimal> targets = new ArrayList<>();
    int baseFi = -1;
    for (int i = 0; i < 3; i++) {
      Path path = path(in, rates[i].doubleValue() / 100);
      scenarios.add(new Scenario(keys[i], rates[i], month(in, path.fiMonth()), age(in, path.fiMonth()),
          path.fiMonth() < 0 ? null : money(path.targets()[path.fiMonth()])));
      if (i == 1) {
        baseFi = path.fiMonth();
      }
      lines.add(yearly(path.values()));
      if (i == 1) {
        targets = yearly(path.targets());
      }
    }
    List<String> labels = new ArrayList<>();
    for (int y = 0; y < lines.get(1).size(); y++) {
      labels.add(in.start().plusYears(y).toString());
    }
    double r = base.doubleValue() / 100;
    List<Lever> levers = List.of(
        lever("SAVE_100_MORE", in, new Inputs(in.start(), in.birthDate(), in.investable(), in.basis(), in.expenses(),
            in.swr(), in.saving() + 100, in.increase(), in.pension(), in.pensionAge(), in.pot()), r),
        lever("EXPENSES_10_LESS", in, new Inputs(in.start(), in.birthDate(), in.investable(), in.basis(),
            in.expenses() * 0.9, in.swr(), in.saving(), in.increase(), in.pension(), in.pensionAge(), in.pot()), r),
        lever("HALF_FROM_WORK", in, new Inputs(in.start(), in.birthDate(), in.investable(), in.basis(),
            in.expenses() * 0.5, in.swr(), in.saving(), in.increase(), in.pension(), in.pensionAge(), in.pot()), r));
    return new Result(expenses, fiNumber, numbers, scenarios, levers, labels, lines.get(0), lines.get(1), lines.get(2),
        targets);
  }

  private static Lever lever(String key, Inputs base, Inputs changed, double rate) {
    int m = path(changed, rate).fiMonth();
    return new Lever(key, month(base, m), age(base, m));
  }

  /** month by month: the values, the FI number of every month, the first month where the value reaches it (-1: never) */
  record Path(double[] values, double[] targets, int fiMonth) {
  }

  static Path path(Inputs in, double yearlyRate) {
    int months = MAX_YEARS * 12;
    double[] values = new double[months + 1];
    double[] targets = new double[months + 1];
    double monthly = Math.pow(1 + yearlyRate, 1.0 / 12) - 1;
    double value = in.investable();
    double basis = Math.min(in.basis(), value);
    // the locked pot grows at the same rate, with its contributions until FI (no work, no contributions), and counts
    // only from its access age; without a birth date that age is never known: it never counts
    Pot p = in.pot() == null ? Pot.NONE : in.pot();
    double pot = p.value();
    int opens = p.accessAge() == null || in.birthDate() == null ? Integer.MAX_VALUE
        : monthsTo(in, in.birthDate().plusYears(p.accessAge()));
    int fi = -1;
    for (int k = 0; k <= months; k++) {
      if (k > 0) {
        double saving = in.saving() * Math.pow(1 + in.increase(), (k - 1) / 12);
        value = value * (1 + monthly) + saving;
        basis += saving;
        pot = pot * (1 + monthly) + (fi < 0 ? p.monthly() : 0);
      }
      double usable = value + (k >= opens ? pot : 0);
      values[k] = usable;
      targets[k] = target(in, k, value, basis);
      if (fi < 0 && usable >= targets[k]) {
        fi = k;
      }
    }
    return new Path(values, targets, fi);
  }

  /**
   * The FI number at month {@code k}: the expenses (less the pension once its age is reached) gross of the tax on the
   * gain share, over the withdrawal rate; before the pension age plus the bridge: the pension part of the expenses for
   * the years left until then.
   */
  static double target(Inputs in, int k, double value, double basis) {
    double gainShare = value > 0 ? Math.max(0, (value - basis) / value) : 0;
    double gross = 1 / (1 - TAX * gainShare);
    // the pension counts only with its age and the birth date (to know when it starts)
    if (in.pension() <= 0 || in.pensionAge() == null || in.birthDate() == null) {
      return in.expenses() / in.swr() * gross;
    }
    double after = Math.max(0, in.expenses() - in.pension());
    LocalDate at = in.start().plusMonths(k).atDay(1);
    double age = Period.between(in.birthDate(), at).toTotalMonths() / 12.0;
    double yearsToPension = Math.max(0, in.pensionAge() - age);
    // never more than without the pension: a bridge longer than the perpetuity is just the perpetuity
    return Math.min(in.expenses() / in.swr(), after / in.swr() + (in.expenses() - after) * yearsToPension) * gross;
  }

  /** months from the start to the month of {@code day} (0 when it is past) */
  private static int monthsTo(Inputs in, LocalDate day) {
    YearMonth m = YearMonth.from(day);
    return m.isAfter(in.start()) ? (int) java.time.temporal.ChronoUnit.MONTHS.between(in.start(), m) : 0;
  }

  private static String month(Inputs in, int k) {
    return k < 0 ? null : in.start().plusMonths(k).toString();
  }

  private static Integer age(Inputs in, int k) {
    return k < 0 || in.birthDate() == null ? null : Period.between(in.birthDate(), in.start().plusMonths(k).atDay(1)).getYears();
  }

  /** one value a year (month 0, 12, 24...), up to 5 years after the base FI or 40 years, at most */
  private static List<BigDecimal> yearly(double[] values) {
    List<BigDecimal> out = new ArrayList<>();
    for (int k = 0; k < values.length && k <= 40 * 12; k += 12) {
      out.add(money(values[k]));
    }
    return out;
  }

  private static BigDecimal money(double v) {
    return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
  }

  // --- settings -------------------------------------------------------------------------------------------------

  static Settings view(FireSettings f) {
    return new Settings(f.getBirthDate(), f.getExpectedExpenses(), f.getMonths(), f.getWithdrawalRate(),
        f.getMonthlySaving(), f.getSavingIncrease(), f.getRatePrudent(), f.getRateBase(), f.getRateOptimistic(),
        f.isIncludeRealEstate(), f.isIncludeOtherAssets(), f.isIncludeDebts(), ids(f.getExcludedCategories()),
        ids(f.getExcludedMovements()), f.getPensionMonthly(), f.getPensionAge());
  }

  static List<Long> ids(String csv) {
    return csv == null || csv.isBlank() ? List.of()
        : Arrays.stream(csv.split(",")).map(String::trim).filter(x -> x.matches("-?\\d{1,18}")).map(Long::valueOf)
            .distinct().toList();
  }

  /** a field null keeps the stored one, except the ones that can be emptied (expected expenses, saving, pension) */
  static void apply(FireSettings f, Settings r) {
    if (r == null) {
      throw Checks.bad("BAD_BODY");
    }
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    if (r.birthDate() != null) {
      if (r.birthDate().isAfter(today) || r.birthDate().isBefore(today.minusYears(110))) {
        throw Checks.bad("FIRE_BIRTH_DATE");
      }
      f.setBirthDate(r.birthDate());
    }
    f.setExpectedExpenses(amount(r.expectedExpenses(), "FIRE_EXPENSES"));
    if (r.months() != null) {
      if (r.months() != 12 && r.months() != 24) {
        throw Checks.bad("FIRE_MONTHS");
      }
      f.setMonths(r.months());
    }
    if (r.withdrawalRate() != null) {
      f.setWithdrawalRate(percent(r.withdrawalRate(), 1, 10, "FIRE_WITHDRAWAL_RATE"));
    }
    f.setMonthlySaving(amount(r.monthlySaving(), "FIRE_SAVING"));
    if (r.savingIncrease() != null) {
      f.setSavingIncrease(percent(r.savingIncrease(), 0, 20, "FIRE_SAVING_INCREASE"));
    }
    if (r.ratePrudent() != null) {
      f.setRatePrudent(percent(r.ratePrudent(), -5, 15, "FIRE_RATE"));
    }
    if (r.rateBase() != null) {
      f.setRateBase(percent(r.rateBase(), -5, 15, "FIRE_RATE"));
    }
    if (r.rateOptimistic() != null) {
      f.setRateOptimistic(percent(r.rateOptimistic(), -5, 15, "FIRE_RATE"));
    }
    if (f.getRatePrudent().compareTo(f.getRateBase()) > 0 || f.getRateBase().compareTo(f.getRateOptimistic()) > 0) {
      throw Checks.bad("FIRE_RATE_ORDER");
    }
    if (r.includeRealEstate() != null) {
      f.setIncludeRealEstate(r.includeRealEstate());
    }
    if (r.includeOtherAssets() != null) {
      f.setIncludeOtherAssets(r.includeOtherAssets());
    }
    if (r.includeDebts() != null) {
      f.setIncludeDebts(r.includeDebts());
    }
    if (r.excludedCategories() != null) {
      f.setExcludedCategories(csv(r.excludedCategories(), 2000));
    }
    if (r.excludedMovements() != null) {
      f.setExcludedMovements(csv(r.excludedMovements(), 4000));
    }
    f.setPensionMonthly(amount(r.pensionMonthly(), "FIRE_PENSION"));
    if (r.pensionAge() != null && (r.pensionAge() < 50 || r.pensionAge() > 80)) {
      throw Checks.bad("FIRE_PENSION_AGE");
    }
    f.setPensionAge(f.getPensionMonthly() == null ? null : r.pensionAge());
    if (f.getPensionMonthly() != null && f.getPensionAge() == null) {
      throw Checks.bad("FIRE_PENSION_AGE");
    }
  }

  private static String csv(List<Long> ids, int max) {
    String s = ids.stream().filter(Objects::nonNull).distinct().map(String::valueOf).collect(Collectors.joining(","));
    if (s.length() > max) {
      throw Checks.bad("FIRE_TOO_MANY");
    }
    return s;
  }

  private static BigDecimal amount(BigDecimal v, String code) {
    if (v == null) {
      return null;
    }
    if (v.signum() < 0 || v.compareTo(new BigDecimal("100000000")) > 0 || v.stripTrailingZeros().scale() > 2) {
      throw Checks.bad(code);
    }
    return v;
  }

  private static BigDecimal percent(BigDecimal v, double min, double max, String code) {
    if (v.doubleValue() < min || v.doubleValue() > max || v.stripTrailingZeros().scale() > 2) {
      throw Checks.bad(code);
    }
    return v.setScale(2, RoundingMode.HALF_UP);
  }
}
