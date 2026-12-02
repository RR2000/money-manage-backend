package com.rondinella.moneymanageapi.planned;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.inflation.Inflation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NoSuchElementException;

/**
 * Planned expenses: a big cost that comes back every N years (a car, a roof, a boiler), with its amount in euro at a
 * reference month. Nothing here is a movement: these are future costs, kept apart from the movement-based numbers.
 * <ul>
 *   <li>Indexing: amount at month M = amount x P(M) / P(reference month), with P the price level: the HICP index
 *   ({@link Inflation}) for the months it has (outside the data, the nearest month), and after its last month L the
 *   index of L growing at the default inflation r ({@link Inflation#defaultRate()}, the 10-year average, 2% without
 *   data): P(M) = P(L) x (1 + r)^(months from L to M / 12). Without any index data, P = 1 up to this month and grows
 *   at r after it.</li>
 *   <li>Due month: the next due month as written; once it has passed, N years later, again until it is this month or
 *   later.</li>
 *   <li>{@code amountAtDue}: the amount indexed to the due month (euro of then); {@code amountToday}: indexed to this
 *   month (euro of today).</li>
 *   <li>Monthly set-aside = amountAtDue / (N x 12): the cost of one cycle spread over its months.</li>
 *   <li>Yearly (for FIRE, which counts in euro of today) = amountToday / N. FIRE keeps it in the expenses after
 *   financial independence too, as a separate part (plannedYearly).</li>
 * </ul>
 * Amounts rounded to the cent (half up) at the end. Errors with a code (400): NAME_REQUIRED, NAME_TOO_LONG,
 * AMOUNT_REQUIRED, AMOUNT_RANGE, PLANNED_REFERENCE (missing), DATE_IN_FUTURE (reference month after this month),
 * PLANNED_EVERY_YEARS (missing, below 1 or above 100), PLANNED_NEXT_DUE (missing), DATE_RANGE, TOO_MANY.
 */
@Service
public class PlannedExpenses {

  static final int MAX_ITEMS = 500;
  static final int MAX_YEARS = 100;

  /** {@code referenceMonth} and {@code nextDue}: "2021-05" */
  public record Request(String name, BigDecimal amount, YearMonth referenceMonth, Integer everyYears,
                        YearMonth nextDue) {
  }

  /**
   * {@code nextDue} as written, {@code dueMonth} the next one from this month on; amounts in euro: {@code amountToday}
   * of today, {@code amountAtDue} of the due month, {@code monthlySetAside} a month, {@code yearly} a year (of today).
   */
  public record View(Long id, String name, BigDecimal amount, YearMonth referenceMonth, int everyYears,
                     YearMonth nextDue, YearMonth dueMonth, BigDecimal amountToday, BigDecimal amountAtDue,
                     BigDecimal monthlySetAside, BigDecimal yearly) {
  }

  /**
   * {@code month}: this month; {@code inflationRate}: the yearly rate in percent used after {@code indexLastMonth}
   * (null: no index data); totals of the monthly set-aside and of the yearly amounts.
   */
  public record Answer(YearMonth month, BigDecimal inflationRate, YearMonth indexLastMonth, List<View> items,
                       BigDecimal monthlySetAside, BigDecimal yearly) {
  }

  /** the price levels for the maths: the index, its default rate after the last month (a fraction), this month */
  record Prices(NavigableMap<YearMonth, Double> index, double rate, YearMonth month) {

    /** P(m), see the class comment */
    double level(YearMonth m) {
      YearMonth last = index.isEmpty() ? month : index.lastKey();
      double atLast = index.isEmpty() ? 1 : index.get(last);
      if (!m.isAfter(last)) {
        if (index.isEmpty()) {
          return 1;
        }
        Map.Entry<YearMonth, Double> e = index.floorEntry(m);
        return (e != null ? e : index.firstEntry()).getValue();
      }
      return atLast * Math.pow(1 + rate, ChronoUnit.MONTHS.between(last, m) / 12.0);
    }

    /** {@code amount} of {@code from} in euro of {@code to} */
    double indexed(BigDecimal amount, YearMonth from, YearMonth to) {
      return amount.doubleValue() * level(to) / level(from);
    }
  }

  private final PlannedExpenseRepository repository;
  private final Inflation inflation;

  public PlannedExpenses(PlannedExpenseRepository repository, Inflation inflation) {
    this.repository = repository;
    this.inflation = inflation;
  }

  @Transactional(readOnly = true)
  public Answer list(LocalDate today) {
    Prices prices = prices(today);
    List<View> items = repository.findAll().stream().map(p -> view(p, prices))
        .sorted(Comparator.comparing(View::dueMonth).thenComparing(View::id)).toList();
    BigDecimal monthly = items.stream().map(View::monthlySetAside).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal yearly = items.stream().map(View::yearly).reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Answer(prices.month(), BigDecimal.valueOf(prices.rate() * 100).setScale(1, RoundingMode.HALF_UP),
        prices.index().isEmpty() ? null : prices.index().lastKey(), items, monthly, yearly);
  }

  /** for FIRE: the sum of the yearly amounts, euro of today */
  @Transactional(readOnly = true)
  public BigDecimal yearly(LocalDate today) {
    return list(today).yearly();
  }

  @Transactional
  public View create(Request request, LocalDate today) {
    if (repository.count() >= MAX_ITEMS) {
      throw Checks.bad("TOO_MANY");
    }
    PlannedExpense p = new PlannedExpense();
    fill(p, request, today);
    return view(repository.saveAndFlush(p), prices(today));
  }

  @Transactional
  public View update(long id, Request request, LocalDate today) {
    PlannedExpense p = repository.findById(id).orElseThrow(NoSuchElementException::new);
    fill(p, request, today);
    return view(repository.saveAndFlush(p), prices(today));
  }

  @Transactional
  public void delete(long id) {
    repository.delete(repository.findById(id).orElseThrow(NoSuchElementException::new));
  }

  private Prices prices(LocalDate today) {
    return new Prices(inflation.index(), inflation.defaultRate().doubleValue() / 100, YearMonth.from(today));
  }

  static void fill(PlannedExpense p, Request r, LocalDate today) {
    if (r == null) {
      throw Checks.bad("NAME_REQUIRED");
    }
    p.setName(Checks.name(r.name()));
    p.setAmount(Checks.amount(r.amount()));
    if (r.referenceMonth() == null) {
      throw Checks.bad("PLANNED_REFERENCE");
    }
    p.setReferenceMonth(Checks.past(r.referenceMonth().atDay(1), today));
    if (r.everyYears() == null || r.everyYears() < 1 || r.everyYears() > MAX_YEARS) {
      throw Checks.bad("PLANNED_EVERY_YEARS");
    }
    p.setEveryYears(r.everyYears());
    if (r.nextDue() == null) {
      throw Checks.bad("PLANNED_NEXT_DUE");
    }
    p.setNextDue(Checks.date(r.nextDue().atDay(1), today));
  }

  static View view(PlannedExpense p, Prices prices) {
    YearMonth reference = YearMonth.from(p.getReferenceMonth());
    int years = p.getEveryYears();
    YearMonth due = dueMonth(YearMonth.from(p.getNextDue()), years, prices.month());
    double today = prices.indexed(p.getAmount(), reference, prices.month());
    double atDue = prices.indexed(p.getAmount(), reference, due);
    return new View(p.getId(), p.getName(), p.getAmount(), reference, years, YearMonth.from(p.getNextDue()), due,
        money(today), money(atDue), money(atDue / (years * 12.0)), money(today / years));
  }

  /** {@code nextDue}, or N years after it as many times as needed to reach {@code month} */
  static YearMonth dueMonth(YearMonth nextDue, int everyYears, YearMonth month) {
    if (!nextDue.isBefore(month)) {
      return nextDue;
    }
    long cycle = everyYears * 12L;
    long behind = ChronoUnit.MONTHS.between(nextDue, month);
    return nextDue.plusMonths((behind + cycle - 1) / cycle * cycle);
  }

  private static BigDecimal money(double v) {
    return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
  }
}
