package com.rondinella.moneymanageapi.assets;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The plan of an instalment loan on made-up numbers. */
class ScheduleTests {

  private static Debt loan(String rate) {
    Debt d = new Debt();
    d.setId(1L);
    d.setBalance(new BigDecimal("999"));
    d.setPrincipal(new BigDecimal("20000"));
    d.setAnnualRate(new BigDecimal(rate));
    d.setMonthlyPayment(new BigDecimal("377.42"));
    d.setFirstPayment(LocalDate.of(2026, 3, 15));
    d.setPayments(60);
    return d;
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  @Test
  void whatIsLeftFallsWithEveryInstalment() {
    Debt d = loan("5");
    // not borrowed yet a month before the first instalment; borrowed from then until it is due
    same("0", Schedule.balance(d, LocalDate.of(2026, 1, 31)));
    same("20000.00", Schedule.balance(d, LocalDate.of(2026, 2, 20)));
    same("20000.00", Schedule.balance(d, LocalDate.of(2026, 3, 14)));
    // after the first: 20000 * (1 + 0.05/12) - 377.42
    same("19705.91", Schedule.balance(d, LocalDate.of(2026, 3, 15)));
    // after 12 (the payment fits 60 months at 5%): about four fifths and a bit left
    BigDecimal year = Schedule.balance(d, LocalDate.of(2027, 2, 20));
    assertEquals(16380, year.doubleValue(), 15);
    // the last one pays it off
    same("0", Schedule.balance(d, LocalDate.of(2031, 2, 15)));
    assertEquals(LocalDate.of(2031, 2, 15), Schedule.lastPayment(d));
    // without interest: what was borrowed minus the instalments
    Debt free = loan("0");
    same("19245.16", Schedule.balance(free, LocalDate.of(2026, 4, 20)));
  }

  @Test
  void withoutAPlanTheBalanceWrittenAndACreditFollowsItsDebt() {
    Debt d = loan("5");
    d.setPayments(null);
    assertNull(Schedule.balanceOn(d, LocalDate.of(2026, 6, 1)));
    same("999", Schedule.balance(d, LocalDate.of(2026, 6, 1)));

    Debt planned = loan("5");
    OtherAsset credit = new OtherAsset();
    credit.setKind("RECEIVABLE");
    credit.setEstimatedValue(new BigDecimal("1"));
    credit.setFollowsDebtId(1L);
    same("19705.91", Schedule.valueOn(credit, Map.of(1L, planned), LocalDate.of(2026, 3, 20)));
    // its debt deleted: the value written
    same("1", Schedule.valueOn(credit, Map.of(), LocalDate.of(2026, 3, 20)));
  }
}
