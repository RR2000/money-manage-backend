package com.rondinella.moneymanageapi.fire;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The FI date from fixed numbers: FI number, taxes on the gain, saving, returns, pension, levers. */
class FireProjectionTests {

  private static final YearMonth START = YearMonth.of(2026, 12);
  private static final LocalDate BORN = LocalDate.of(2000, 4, 15);

  private static Fire.Inputs inputs(double investable, double basis, double expenses, double saving, double pension,
                                    Integer pensionAge) {
    return new Fire.Inputs(START, BORN, investable, basis, expenses, 0.035, saving, 0, pension, pensionAge);
  }

  @Test
  void theFiNumberIsTheExpensesOverTheRateGrossOfTheTaxOnTheGain() {
    // no gain: 21000 / 3.5% = 600000
    assertEquals(600000, Fire.target(inputs(0, 0, 21000, 0, 0, null), 0, 100000, 100000), 0.01);
    // half of the value is gain: 26% on half of it -> / (1 - 0.13)
    assertEquals(600000 / 0.87, Fire.target(inputs(0, 0, 21000, 0, 0, null), 0, 100000, 50000), 0.01);
  }

  @Test
  void alreadyThereOrNeverAndTheDateGrowsWithTheExpenses() {
    assertEquals(0, Fire.path(inputs(1_000_000, 1_000_000, 21000, 0, 0, null), 0.04).fiMonth());
    assertEquals(-1, Fire.path(inputs(0, 0, 21000, 0, 0, null), 0.04).fiMonth(), "nothing saved, nothing invested");
    int cheap = Fire.path(inputs(50000, 40000, 18000, 1000, 0, null), 0.04).fiMonth();
    int dear = Fire.path(inputs(50000, 40000, 24000, 1000, 0, null), 0.04).fiMonth();
    assertTrue(cheap > 0 && dear > cheap, cheap + " " + dear);
    int more = Fire.path(inputs(50000, 40000, 18000, 1100, 0, null), 0.04).fiMonth();
    assertTrue(more < cheap);
  }

  @Test
  void aPensionLowersTheNumberAfterItsAgeWithABridgeBefore() {
    Fire.Inputs none = inputs(0, 0, 24000, 0, 0, null);
    Fire.Inputs pension = inputs(0, 0, 24000, 0, 12000, 67);
    // at 26 (now) the bridge of 40 years is longer than the perpetuity: the same number as without the pension
    assertEquals(Fire.target(none, 0, 1, 1), Fire.target(pension, 0, 1, 1), 0.01);
    // at 60 years and 7 months: 12000 / 3.5% + 12000 x 6 years and 5 months of bridge
    double at60 = Fire.target(pension, 12 * 34, 1, 1);
    assertTrue(at60 < Fire.target(none, 12 * 34, 1, 1), "less than without pension");
    assertEquals(12000 / 0.035 + 12000 * (67 - 60 - 7.0 / 12), at60, 1);
    // after 67: only what the pension does not cover
    assertEquals(12000 / 0.035, Fire.target(pension, 12 * 45, 1, 1), 0.01);
  }

  @Test
  void theResultWithScenariosAgesAndLevers() {
    Fire.Result r = Fire.project(inputs(80000, 60000, 20000, 1000, 0, null), new BigDecimal("2"), new BigDecimal("4"),
        new BigDecimal("5.5"), 26);
    assertEquals(3, r.scenarios().size());
    assertEquals(3, r.fiNumbers().size());
    Fire.Scenario prudent = r.scenarios().get(0);
    Fire.Scenario base = r.scenarios().get(1);
    Fire.Scenario optimistic = r.scenarios().get(2);
    assertTrue(prudent.fiMonth().compareTo(base.fiMonth()) > 0 && base.fiMonth().compareTo(optimistic.fiMonth()) > 0);
    assertTrue(base.age() > 26);
    assertEquals(3, r.levers().size());
    assertTrue(r.levers().get(0).fiMonth().compareTo(base.fiMonth()) <= 0, "saving 100 more is not later");
    assertTrue(r.levers().get(2).fiMonth().compareTo(r.levers().get(1).fiMonth()) < 0, "half from work is earlier");
    assertEquals(r.labels().size(), r.base().size());
    assertEquals(r.base().size(), r.target().size());
    assertNull(Fire.project(inputs(0, 0, 20000, 0, 0, null), new BigDecimal("2"), new BigDecimal("4"),
        new BigDecimal("5.5"), 26).scenarios().get(1).fiMonth());
  }
}
