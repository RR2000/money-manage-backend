package com.rondinella.moneymanageapi.planned;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The indexing, the due month, the monthly set-aside and the yearly amount, from a fixed index. Made-up data only. */
class PlannedExpensesMathTests {

  private static final YearMonth NOW = YearMonth.of(2026, 12);

  private static NavigableMap<YearMonth, Double> index() {
    NavigableMap<YearMonth, Double> idx = new TreeMap<>();
    idx.put(YearMonth.of(2020, 1), 100.0);
    idx.put(YearMonth.of(2023, 6), 112.0);
    idx.put(YearMonth.of(2026, 10), 120.0);
    return idx;
  }

  private static PlannedExpense item(String amount, YearMonth reference, int years, YearMonth nextDue) {
    PlannedExpense p = new PlannedExpense();
    p.setId(1L);
    p.setName("Boiler");
    p.setAmount(new BigDecimal(amount));
    p.setReferenceMonth(reference.atDay(1));
    p.setEveryYears(years);
    p.setNextDue(nextDue.atDay(1));
    return p;
  }

  @Test
  void pastMonthsUseTheIndexFutureMonthsTheDefaultRate() {
    PlannedExpenses.Prices prices = new PlannedExpenses.Prices(index(), 0.02, NOW);
    assertEquals(100.0, prices.level(YearMonth.of(2019, 3)), 1e-9, "before the data: the first month");
    assertEquals(112.0, prices.level(YearMonth.of(2024, 2)), 1e-9, "a month without a value: the one before");
    assertEquals(120.0, prices.level(YearMonth.of(2026, 10)), 1e-9);
    // after the last month: 2% a year from it
    assertEquals(120 * 1.02 * 1.02, prices.level(YearMonth.of(2028, 10)), 1e-9);
    assertEquals(120 * Math.pow(1.02, 2 / 12.0), prices.level(NOW), 1e-9);
  }

  @Test
  void indexedAmountSetAsideAndYearly() {
    PlannedExpenses.Prices prices = new PlannedExpenses.Prices(index(), 0.02, NOW);
    PlannedExpenses.View v = PlannedExpenses.view(item("1000.00", YearMonth.of(2020, 1), 4, YearMonth.of(2028, 10)),
        prices);
    assertEquals(YearMonth.of(2028, 10), v.dueMonth());
    // at the due month: 1000 x 120 x 1.02^2 / 100
    assertEquals(new BigDecimal("1248.48"), v.amountAtDue());
    // a cycle is 4 x 12 months: 1248.48 / 48
    assertEquals(new BigDecimal("26.01"), v.monthlySetAside());
    // euro of today: 1000 x 120 x 1.02^(2/12) / 100 = 1203.97; a year: / 4
    assertEquals(new BigDecimal("1203.97"), v.amountToday());
    assertEquals(new BigDecimal("300.99"), v.yearly());
  }

  @Test
  void aPastDueMonthMovesOnByWholeCycles() {
    assertEquals(YearMonth.of(2027, 5), PlannedExpenses.dueMonth(YearMonth.of(2018, 5), 3, NOW));
    assertEquals(NOW, PlannedExpenses.dueMonth(YearMonth.of(2023, 12), 3, NOW), "due this month: still this month");
    assertEquals(YearMonth.of(2027, 1), PlannedExpenses.dueMonth(YearMonth.of(2026, 1), 1, NOW));
    assertEquals(YearMonth.of(2040, 3), PlannedExpenses.dueMonth(YearMonth.of(2040, 3), 12, NOW));
  }

  @Test
  void withoutIndexDataTodayIsTheReferenceAndTheFutureGrowsAtTheRate() {
    PlannedExpenses.Prices prices = new PlannedExpenses.Prices(new TreeMap<>(), 0.02, NOW);
    PlannedExpenses.View v = PlannedExpenses.view(item("1000", YearMonth.of(2010, 1), 1, YearMonth.of(2027, 12)), prices);
    assertEquals(new BigDecimal("1000.00"), v.amountToday());
    assertEquals(new BigDecimal("1020.00"), v.amountAtDue());
    assertEquals(new BigDecimal("85.00"), v.monthlySetAside());
    assertEquals(new BigDecimal("1000.00"), v.yearly());
  }

  @Test
  void theChecks() {
    LocalDate today = NOW.atDay(2);
    PlannedExpense p = new PlannedExpense();
    PlannedExpenses.fill(p, new PlannedExpenses.Request(" Roof ", new BigDecimal("8000"), YearMonth.of(2024, 3), 25,
        YearMonth.of(2049, 3)), today);
    assertEquals("Roof", p.getName());
    assertEquals(LocalDate.of(2024, 3, 1), p.getReferenceMonth());
    assertEquals(LocalDate.of(2049, 3, 1), p.getNextDue());
    refused("NAME_REQUIRED", new PlannedExpenses.Request(" ", BigDecimal.ONE, NOW, 1, NOW), today);
    refused("AMOUNT_REQUIRED", new PlannedExpenses.Request("x", null, NOW, 1, NOW), today);
    refused("AMOUNT_RANGE", new PlannedExpenses.Request("x", new BigDecimal("-1"), NOW, 1, NOW), today);
    refused("PLANNED_REFERENCE", new PlannedExpenses.Request("x", BigDecimal.ONE, null, 1, NOW), today);
    refused("DATE_IN_FUTURE", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW.plusMonths(1), 1, NOW), today);
    refused("PLANNED_EVERY_YEARS", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW, 0, NOW), today);
    refused("PLANNED_EVERY_YEARS", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW, 101, NOW), today);
    refused("PLANNED_EVERY_YEARS", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW, null, NOW), today);
    refused("PLANNED_NEXT_DUE", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW, 1, null), today);
    refused("DATE_RANGE", new PlannedExpenses.Request("x", BigDecimal.ONE, NOW, 1, NOW.plusYears(101)), today);
  }

  private static void refused(String code, PlannedExpenses.Request r, LocalDate today) {
    var e = org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
        () -> PlannedExpenses.fill(new PlannedExpense(), r, today));
    assertEquals(code, e.getReason());
  }
}
