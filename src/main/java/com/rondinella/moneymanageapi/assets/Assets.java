package com.rondinella.moneymanageapi.assets;

import com.rondinella.moneymanageapi.realestate.RealEstate;
import com.rondinella.moneymanageapi.realestate.RealEstateRepository;
import com.rondinella.moneymanageapi.realestate.RealEstateService;
import com.rondinella.moneymanageapi.realestate.RealEstateTimeline;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * The assets page: real estate, other assets (a car, gold, money in another currency, a loan given) and debts, with
 * their totals today by currency (never converted). The rules of what counts on a day are the same as in the net
 * worth: real estate with the value of its timeline that day times the share owned ({@link RealEstateTimeline}, from
 * its purchase date on), another asset from the day of its estimate on (on every day when the day is not known), a
 * debt with what is left today on every day (its past is not rebuilt). The taxes on realised gains (Taxes) are listed
 * apart, and the open ones are debts in euro.
 */
@Service
public class Assets {

  public static final String EURO = "EUR";
  /** car or motorbike, gold and precious metals, cash or an account in another currency, money lent, anything else */
  public static final Set<String> KINDS = Set.of("VEHICLE", "GOLD", "CASH", "RECEIVABLE", "OTHER");
  /** of each type, per user */
  static final int MAX_ITEMS = 500;
  /** an estimate of the end further than this is "never" */
  static final int MAX_MONTHS = 1200;

  /** {@code followsDebtId}: a credit (RECEIVABLE) worth what is left of that debt; then value and currency are its */
  public record OtherAssetRequest(String name, String kind, BigDecimal value, String currency, LocalDate valuedOn,
                                  Long followsDebtId, String givenText, String repaidText) {
  }

  /**
   * {@code principal}, {@code firstPayment}, {@code payments}: the amortisation plan, all three with the monthly
   * payment or none; with it, the balance is computed by day (the one sent is not needed).
   */
  public record DebtRequest(String name, BigDecimal balance, String currency, BigDecimal annualRate,
                            BigDecimal monthlyPayment, LocalDate endDate, BigDecimal principal, LocalDate firstPayment,
                            Integer payments, LocalDate disbursedOn) {
  }

  /** a credit that follows the movements: its texts, and what was given and repaid by today */
  public record OtherAssetView(Long id, String name, String kind, BigDecimal value, String currency, LocalDate valuedOn,
                               Long followsDebtId, String givenText, String repaidText, BigDecimal given,
                               BigDecimal repaid, BigDecimal interestCovered) {
  }

  /**
   * How a debt ends: PAID (nothing left), END_DATE (the date given), ESTIMATE (from payment and rate), NEVER (the
   * payment does not cover the interest), UNKNOWN (no date and no payment). {@code monthsLeft}: from today to
   * {@code expectedEnd}, rounded up (negative when the end date has passed).
   */
  public record Payoff(String kind, LocalDate expectedEnd, Integer monthsLeft) {
  }

  /** {@code balance}: what is left today (by the plan when there is one, {@code planned}) */
  public record DebtView(Long id, String name, BigDecimal balance, String currency, BigDecimal annualRate,
                         BigDecimal monthlyPayment, LocalDate endDate, Payoff payoff, BigDecimal principal,
                         LocalDate firstPayment, Integer payments, boolean planned, LocalDate disbursedOn) {
  }

  /** what counts today in one currency; debts are negative, net = real estate + other assets + debts */
  public record Total(String currency, BigDecimal realEstate, BigDecimal otherAssets, BigDecimal debts, BigDecimal net) {
  }

  /**
   * A property on the assets page: {@code currentEstimatedValue} is the value of the whole property today (null: it
   * does not count today), {@code ownedValue} the part owned, {@code valueKind} where the value comes from (PURCHASE,
   * MANUAL, MIGRATED, ESTIMATE).
   */
  public record RealEstateView(Long id, String name, String address, LocalDate purchaseDate, BigDecimal purchasePrice,
                               BigDecimal currentEstimatedValue, BigDecimal monthlyRent, BigDecimal monthlyExpenses,
                               String currency, BigDecimal ownershipPercent, BigDecimal ownedValue, String valueKind) {
  }

  /**
   * {@code totals}: euro first (always there), then the other currencies in alphabetical order; {@code taxes}: the
   * liabilities of the taxes on realised gains, open and paid (the open ones are in the euro debts).
   */
  public record Answer(String currency, LocalDate today, List<RealEstateView> realEstates, List<OtherAssetView> otherAssets,
                       List<DebtView> debts, List<Total> totals,
                       List<com.rondinella.moneymanageapi.taxes.TaxRules.Liability> taxes) {
  }

  private final RealEstateRepository realEstates;
  private final RealEstateService realEstateService;
  private final OtherAssetRepository others;
  private final DebtRepository debts;
  private final jakarta.persistence.EntityManager em;
  private final com.rondinella.moneymanageapi.taxes.Taxes taxes;

  public Assets(RealEstateRepository realEstates, RealEstateService realEstateService, OtherAssetRepository others,
                DebtRepository debts, jakarta.persistence.EntityManager em,
                @org.springframework.context.annotation.Lazy com.rondinella.moneymanageapi.taxes.Taxes taxes) {
    this.em = em;
    this.taxes = taxes;
    this.realEstates = realEstates;
    this.realEstateService = realEstateService;
    this.others = others;
    this.debts = debts;
  }

  @Transactional(readOnly = true)
  public Answer summary(LocalDate today) {
    Map<Long, RealEstateTimeline> timelines = realEstateService.timelines();
    List<RealEstateView> estates = realEstates.findAll().stream()
        .map(e -> view(e, timelines.get(e.getId()), today))
        .sorted(byValue(RealEstateView::ownedValue).thenComparing(RealEstateView::id)).toList();
    Map<Long, Debt> byId = debtsById();
    Map<Long, java.util.NavigableMap<LocalDate, CreditMovements.Sums>> credits = credits();
    List<OtherAsset> owned = others.findAll().stream()
        .sorted(byValue((OtherAsset a) -> Schedule.valueOn(a, byId, credits, today)).thenComparing(OtherAsset::getId))
        .toList();
    List<Debt> owed = debts.findAll().stream()
        .sorted(byValue((Debt d) -> Schedule.balance(d, today)).thenComparing(Debt::getId)).toList();

    Map<String, BigDecimal[]> sums = new TreeMap<>();
    sums.put(EURO, zeros());
    for (RealEstateView estate : estates) {
      if (estate.ownedValue() != null) {
        add(sums, currencyOf(estate.currency()), 0, estate.ownedValue());
      }
    }
    for (OtherAsset asset : owned) {
      BigDecimal value = Schedule.valueOn(asset, byId, credits, today);
      if (value != null) {
        add(sums, currencyOf(asset.getCurrency()), 1, value);
      }
    }
    for (Debt debt : owed) {
      add(sums, currencyOf(debt.getCurrency()), 2, Schedule.balance(debt, today).negate());
    }
    com.rondinella.moneymanageapi.taxes.TaxRules.Ledger ledger = taxes.ledger(today);
    add(sums, EURO, 2, ledger.owedOn(today).negate());
    List<Total> totals = new ArrayList<>();
    totals.add(total(EURO, sums.get(EURO)));
    sums.forEach((currency, s) -> {
      if (!EURO.equals(currency)) {
        totals.add(total(currency, s));
      }
    });
    return new Answer(EURO, today, estates,
        owned.stream().map(a -> view(a, byId, credits, today)).toList(),
        owed.stream().map(d -> view(d, today)).toList(),
        totals, ledger.liabilities());
  }

  @Transactional
  public OtherAssetView create(OtherAssetRequest request, LocalDate today) {
    if (others.count() >= MAX_ITEMS) {
      throw Checks.bad("TOO_MANY");
    }
    OtherAsset asset = new OtherAsset();
    fill(asset, request, today);
    OtherAsset saved = others.saveAndFlush(asset);
    return view(saved, debtsById(), credits(), today);
  }

  @Transactional
  public OtherAssetView update(long id, OtherAssetRequest request, LocalDate today) {
    OtherAsset asset = others.findById(id).orElseThrow(NoSuchElementException::new);
    fill(asset, request, today);
    OtherAsset saved = others.saveAndFlush(asset);
    return view(saved, debtsById(), credits(), today);
  }

  @Transactional
  public void deleteOther(long id) {
    others.delete(others.findById(id).orElseThrow(NoSuchElementException::new));
  }

  @Transactional
  public DebtView create(DebtRequest request, LocalDate today) {
    if (debts.count() >= MAX_ITEMS) {
      throw Checks.bad("TOO_MANY");
    }
    Debt debt = new Debt();
    fill(debt, request, today);
    return view(debts.save(debt), today);
  }

  @Transactional
  public DebtView update(long id, DebtRequest request, LocalDate today) {
    Debt debt = debts.findById(id).orElseThrow(NoSuchElementException::new);
    fill(debt, request, today);
    return view(debts.save(debt), today);
  }

  @Transactional
  public void deleteDebt(long id) {
    debts.delete(debts.findById(id).orElseThrow(NoSuchElementException::new));
  }

  private void fill(OtherAsset asset, OtherAssetRequest request, LocalDate today) {
    if (request == null) {
      throw Checks.bad("NAME_REQUIRED");
    }
    asset.setName(Checks.name(request.name()));
    if (request.kind() == null || !KINDS.contains(request.kind())) {
      throw Checks.bad("KIND");
    }
    asset.setKind(request.kind());
    String given = request.givenText() == null ? null : request.givenText().strip();
    String repaid = request.repaidText() == null ? null : request.repaidText().strip();
    if (given != null && !given.isEmpty()) {
      // a credit that follows the movements of the money given and repaid: its value comes from them
      if (!"RECEIVABLE".equals(request.kind())) {
        throw Checks.bad("FOLLOWS_KIND");
      }
      // with a debt too: what comes back pays its plan, only the principal lowers the credit
      Long plan = null;
      if (request.followsDebtId() != null) {
        Debt debt = debts.findById(request.followsDebtId()).orElseThrow(() -> Checks.bad("FOLLOWS_DEBT"));
        if (!Schedule.planned(debt)) {
          throw Checks.bad("FOLLOWS_DEBT");
        }
        plan = debt.getId();
      }
      if (given.length() > 500 || (repaid != null && repaid.length() > 500)
          || CreditMovements.texts(given).stream().anyMatch(t -> t.length() < 3)
          || CreditMovements.texts(repaid).stream().anyMatch(t -> t.length() < 3)) {
        throw Checks.bad("FOLLOWS_TEXT");
      }
      asset.setFollowsDebtId(plan);
      asset.setGivenText(given);
      asset.setRepaidText(repaid == null || repaid.isEmpty() ? null : repaid);
      asset.setEstimatedValue(BigDecimal.ZERO);
      asset.setCurrency(EURO);
      asset.setValuedOn(null);
      return;
    }
    asset.setGivenText(null);
    asset.setRepaidText(null);
    if (request.followsDebtId() != null) {
      // a credit worth what is left of a debt: its value and currency come from the debt
      if (!"RECEIVABLE".equals(request.kind())) {
        throw Checks.bad("FOLLOWS_KIND");
      }
      Debt debt = debts.findById(request.followsDebtId()).orElseThrow(() -> Checks.bad("FOLLOWS_DEBT"));
      asset.setFollowsDebtId(debt.getId());
      asset.setEstimatedValue(Schedule.balance(debt, today));
      asset.setCurrency(debt.getCurrency());
      asset.setValuedOn(null);
      return;
    }
    asset.setFollowsDebtId(null);
    asset.setEstimatedValue(Checks.amount(request.value()));
    asset.setCurrency(Checks.currency(request.currency()));
    asset.setValuedOn(Checks.past(request.valuedOn(), today));
  }

  private void fill(Debt debt, DebtRequest request, LocalDate today) {
    if (request == null) {
      throw Checks.bad("NAME_REQUIRED");
    }
    debt.setName(Checks.name(request.name()));
    debt.setCurrency(Checks.currency(request.currency()));
    debt.setAnnualRate(Checks.rate(request.annualRate()));
    debt.setMonthlyPayment(Checks.optionalAmount(request.monthlyPayment()));
    debt.setEndDate(Checks.date(request.endDate(), today));
    boolean anyPlan = request.principal() != null || request.firstPayment() != null || request.payments() != null;
    if (anyPlan) {
      if (request.principal() == null || request.firstPayment() == null || request.payments() == null
          || debt.getMonthlyPayment() == null || debt.getMonthlyPayment().signum() == 0) {
        throw Checks.bad("PLAN_INCOMPLETE");
      }
      if (request.payments() < 1 || request.payments() > 600) {
        throw Checks.bad("PLAN_PAYMENTS");
      }
      debt.setPrincipal(Checks.amount(request.principal()));
      debt.setFirstPayment(Checks.date(request.firstPayment(), today));
      debt.setPayments(request.payments());
      // when the money arrived: not after the first instalment
      LocalDate disbursed = Checks.date(request.disbursedOn(), today);
      if (disbursed != null && disbursed.isAfter(debt.getFirstPayment())) {
        throw Checks.bad("PLAN_DISBURSED");
      }
      debt.setDisbursedOn(disbursed);
      // what is left today by the plan; the end is the last instalment when none is written
      debt.setBalance(Schedule.balance(debt, today));
      if (debt.getEndDate() == null) {
        debt.setEndDate(Schedule.lastPayment(debt));
      }
    } else {
      debt.setPrincipal(null);
      debt.setFirstPayment(null);
      debt.setPayments(null);
      debt.setDisbursedOn(null);
      debt.setBalance(Checks.amount(request.balance()));
    }
  }

  /** every debt by id (the credits that follow one read its plan) */
  public Map<Long, Debt> debtsById() {
    Map<Long, Debt> byId = new java.util.HashMap<>();
    debts.findAll().forEach(d -> byId.put(d.getId(), d));
    return byId;
  }

  /**
   * the other assets in euro that are money, on {@code today}, for FIRE: credits (RECEIVABLE, money that comes back)
   * and cash-like ones (CASH, e.g. a stablecoin or foreign cash)
   */
  @Transactional(readOnly = true)
  public BigDecimal liquidOthers(LocalDate today) {
    Map<Long, Debt> byId = debtsById();
    Map<Long, java.util.NavigableMap<LocalDate, CreditMovements.Sums>> credits = credits();
    BigDecimal sum = BigDecimal.ZERO;
    for (OtherAsset a : others.findAll()) {
      BigDecimal value = Schedule.valueOn(a, byId, credits, today);
      if (("RECEIVABLE".equals(a.getKind()) || "CASH".equals(a.getKind())) && EURO.equals(currencyOf(a.getCurrency()))
          && value != null) {
        sum = sum.add(value);
      }
    }
    return sum;
  }

  private static RealEstateView view(RealEstate e, RealEstateTimeline timeline, LocalDate today) {
    RealEstateTimeline.Point point = timeline == null ? null : timeline.pointOn(today);
    BigDecimal value = point == null ? null : point.value();
    return new RealEstateView(e.getId(), e.getName(), e.getAddress(), e.getPurchaseDate(), e.getPurchasePrice(), value,
        e.getMonthlyRent(), e.getMonthlyExpenses(), e.getCurrency(), e.getOwnershipPercent(),
        value == null ? null : RealEstateTimeline.owned(value, e.getOwnershipPercent()),
        point == null ? null : point.kind());
  }

  /** another asset is in the total from the day of its estimate on (on every day without a date) */
  public static boolean counts(OtherAsset asset, LocalDate day) {
    return asset.getEstimatedValue() != null && (asset.getValuedOn() == null || !asset.getValuedOn().isAfter(day));
  }

  /** the currency of a row, upper case; none written (old real estate rows) is euro */
  public static String currencyOf(String currency) {
    return currency == null || currency.isBlank() ? EURO : currency.strip().toUpperCase(Locale.ROOT);
  }

  /**
   * When a debt is paid off. With an end date, that date. Without one, from the monthly payment P and the monthly rate
   * r (yearly rate / 12) on what is left B: n = ceil(B / P) without interest, otherwise
   * n = ceil(-ln(1 - r B / P) / ln(1 + r)) months (the length of an amortizing loan), never when P <= r B.
   */
  public static Payoff payoff(BigDecimal balance, BigDecimal annualRate, BigDecimal monthlyPayment, LocalDate endDate,
                              LocalDate today) {
    if (balance == null || balance.signum() == 0) {
      return new Payoff("PAID", null, null);
    }
    if (endDate != null) {
      return new Payoff("END_DATE", endDate, monthsBetween(today, endDate));
    }
    if (monthlyPayment == null || monthlyPayment.signum() == 0) {
      return new Payoff("UNKNOWN", null, null);
    }
    double b = balance.doubleValue();
    double p = monthlyPayment.doubleValue();
    double r = annualRate == null ? 0 : annualRate.doubleValue() / 100 / 12;
    double months;
    if (r == 0) {
      months = b / p;
    } else if (p <= r * b) {
      return new Payoff("NEVER", null, null);
    } else {
      months = -Math.log(1 - r * b / p) / Math.log(1 + r);
    }
    // a hair over a whole month is rounding, not one more payment
    int n = (int) Math.ceil(months - 1e-9);
    if (n > MAX_MONTHS) {
      return new Payoff("NEVER", null, null);
    }
    return new Payoff("ESTIMATE", today.plusMonths(n), n);
  }

  /** whole months from {@code from} to {@code to}, rounded up; negative when {@code to} is before */
  static int monthsBetween(LocalDate from, LocalDate to) {
    if (to.isBefore(from)) {
      return -monthsBetween(to, from);
    }
    long months = ChronoUnit.MONTHS.between(from, to);
    return (int) (from.plusMonths(months).isBefore(to) ? months + 1 : months);
  }

  private static OtherAssetView view(OtherAsset a, Map<Long, Debt> debts,
                                     Map<Long, java.util.NavigableMap<LocalDate, CreditMovements.Sums>> credits, LocalDate today) {
    if (CreditMovements.follows(a)) {
      CreditMovements.Sums s = CreditMovements.on(credits.get(a.getId()), today);
      return new OtherAssetView(a.getId(), a.getName(), a.getKind(), s.left().max(BigDecimal.ZERO), a.getCurrency(), null,
          a.getFollowsDebtId(), a.getGivenText(), a.getRepaidText(), s.given(), s.repaid(), s.interest());
    }
    BigDecimal value = a.getFollowsDebtId() != null ? Schedule.valueOn(a, debts, today) : a.getEstimatedValue();
    return new OtherAssetView(a.getId(), a.getName(), a.getKind(), value, a.getCurrency(), a.getValuedOn(),
        a.getFollowsDebtId(), null, null, null, null, null);
  }

  /** the credits that follow the movements: their sums by day (read from the movements once) */
  @Transactional(readOnly = true)
  public Map<Long, java.util.NavigableMap<LocalDate, CreditMovements.Sums>> credits() {
    List<OtherAsset> all = others.findAll();
    if (all.stream().noneMatch(CreditMovements::follows)) {
      return Map.of();
    }
    return CreditMovements.of(all, em.createQuery("SELECT t FROM BankTransaction t WHERE t.source <> "
        + "com.rondinella.moneymanageapi.banktransactions.BankTransaction.Source.DERIVED",
        com.rondinella.moneymanageapi.banktransactions.BankTransaction.class).getResultList(), debtsById());
  }

  private static DebtView view(Debt d, LocalDate today) {
    BigDecimal balance = Schedule.balance(d, today);
    return new DebtView(d.getId(), d.getName(), balance, d.getCurrency(), d.getAnnualRate(),
        d.getMonthlyPayment(), d.getEndDate(),
        payoff(balance, d.getAnnualRate(), d.getMonthlyPayment(), d.getEndDate(), today), d.getPrincipal(),
        d.getFirstPayment(), d.getPayments(), Schedule.planned(d), d.getDisbursedOn());
  }

  /** largest first, rows without a value last */
  private static <T> Comparator<T> byValue(Function<T, BigDecimal> value) {
    return Comparator.comparing(value, Comparator.nullsLast(Comparator.reverseOrder()));
  }

  private static BigDecimal[] zeros() {
    return new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
  }

  private static void add(Map<String, BigDecimal[]> sums, String currency, int part, BigDecimal amount) {
    BigDecimal[] s = sums.computeIfAbsent(currency, c -> zeros());
    s[part] = s[part].add(amount);
  }

  private static Total total(String currency, BigDecimal[] s) {
    return new Total(currency, s[0], s[1], s[2], s[0].add(s[1]).add(s[2]));
  }
}
