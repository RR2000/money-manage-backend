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
