package com.rondinella.moneymanageapi.assets;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * The amortisation plan of a debt (an instalment loan): borrowed {@code principal}, {@code payments} monthly instalments
 * of {@code monthlyPayment} from {@code firstPayment}, at the yearly rate. What is left on a day is the balance after
 * the instalments due by then. Before {@code disbursedOn} (when given; else the month before the first instalment)
 * nothing is owed; from it to the first instalment the whole principal. A credit that follows a debt (money lent on
 * with the same plan) is worth that balance on every day; one that follows the movements, what was given less what
 * came back (CreditMovements).
 */
public final class Schedule {

  private Schedule() {
  }

  /** the debt has a whole plan */
  public static boolean planned(Debt d) {
    return d.getPrincipal() != null && d.getFirstPayment() != null && d.getPayments() != null
        && d.getMonthlyPayment() != null;
  }

  /** instalments due by {@code day} (0 before the first, at most all) */
  static int paidBy(Debt d, LocalDate day) {
    if (day.isBefore(d.getFirstPayment())) {
      return 0;
    }
    long months = ChronoUnit.MONTHS.between(d.getFirstPayment(), day) + 1;
    return (int) Math.min(months, d.getPayments());
  }

  /** what is left on {@code day} by the plan; null when the debt has no plan */
  public static BigDecimal balanceOn(Debt d, LocalDate day) {
    if (!planned(d)) {
      return null;
    }
    LocalDate start = d.getDisbursedOn() != null ? d.getDisbursedOn() : d.getFirstPayment().minusMonths(1);
    if (day.isBefore(start)) {
      return BigDecimal.ZERO;
    }
    if (day.isBefore(d.getFirstPayment())) {
      return d.getPrincipal().setScale(2, RoundingMode.HALF_UP);
    }
    int k = paidBy(d, day);
    if (k >= d.getPayments()) {
      return BigDecimal.ZERO;
    }
    double p = d.getPrincipal().doubleValue();
    double a = d.getMonthlyPayment().doubleValue();
    double r = d.getAnnualRate() == null ? 0 : d.getAnnualRate().doubleValue() / 1200;
    double left;
    if (r == 0) {
      left = p - k * a;
    } else {
      double grown = Math.pow(1 + r, k);
      left = p * grown - a * (grown - 1) / r;
    }
    return BigDecimal.valueOf(Math.max(0, left)).setScale(2, RoundingMode.HALF_UP);
  }

  /** what is left on {@code day}: by the plan when there is one, otherwise the balance written (today's, every day) */
  public static BigDecimal balance(Debt d, LocalDate day) {
    BigDecimal planned = balanceOn(d, day);
    return planned != null ? planned : d.getBalance();
  }

  /** what is left after {@code k} instalments (0 to all) */
  static BigDecimal afterInstalments(Debt d, int k) {
    int n = Math.max(0, Math.min(k, d.getPayments()));
    if (n >= d.getPayments()) {
      return BigDecimal.ZERO;
    }
    double p = d.getPrincipal().doubleValue();
    double a = d.getMonthlyPayment().doubleValue();
    double r = d.getAnnualRate() == null ? 0 : d.getAnnualRate().doubleValue() / 1200;
    double left = r == 0 ? p - n * a : p * Math.pow(1 + r, n) - a * (Math.pow(1 + r, n) - 1) / r;
    return BigDecimal.valueOf(Math.max(0, left)).setScale(2, RoundingMode.HALF_UP);
  }

  /**
   * The principal in {@code repaid} money paid back on a debt's plan by {@code day}: the money goes to the instalments
   * in order (each split into principal and interest by the plan), never more principal than the instalments due by then
   * (an overpayment is interest). Underpaid instalments leave principal not repaid yet (arrears).
   */
  static BigDecimal principalIn(Debt d, BigDecimal repaid, LocalDate day) {
    if (!planned(d) || repaid.signum() <= 0) {
      return BigDecimal.ZERO;
    }
    BigDecimal instalment = d.getMonthlyPayment();
    int full = repaid.divide(instalment, 0, RoundingMode.DOWN).intValue();
    BigDecimal part = repaid.subtract(instalment.multiply(BigDecimal.valueOf(full)));
    BigDecimal principal = d.getPrincipal().subtract(afterInstalments(d, full));
    if (full < d.getPayments() && part.signum() > 0) {
      BigDecimal next = afterInstalments(d, full).subtract(afterInstalments(d, full + 1));
      principal = principal.add(next.multiply(part).divide(instalment, 2, RoundingMode.HALF_UP));
    }
    BigDecimal due = d.getPrincipal().subtract(afterInstalments(d, paidBy(d, day)));
    return principal.min(due).max(BigDecimal.ZERO);
  }

  /** the day of the last instalment */
  public static LocalDate lastPayment(Debt d) {
    return d.getFirstPayment().plusMonths(d.getPayments() - 1L);
  }

  /**
   * The value of another asset on {@code day}, null when it does not count then: a credit that follows a debt is
   * worth what is left of that debt; the others their estimate, from its day on.
   */
  public static BigDecimal valueOn(OtherAsset a, Map<Long, Debt> debts, LocalDate day) {
    return valueOn(a, debts, Map.of(), day);
  }

  public static BigDecimal valueOn(OtherAsset a, Map<Long, Debt> debts,
                                   Map<Long, java.util.NavigableMap<LocalDate, CreditMovements.Sums>> credits, LocalDate day) {
    if (CreditMovements.follows(a)) {
      return CreditMovements.on(credits.get(a.getId()), day).left().max(BigDecimal.ZERO);
    }
    if (a.getFollowsDebtId() != null) {
      Debt d = debts.get(a.getFollowsDebtId());
      if (d != null) {
        return balance(d, day);
      }
    }
    return Assets.counts(a, day) ? a.getEstimatedValue() : null;
  }
}
