package com.rondinella.moneymanageapi.salary;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/** The payslips' TFR against the fund's: timing, fees, months paid together, and what cannot be explained. Made up. */
class TfrCheckTests {

  private static BigDecimal d(String v) {
    return new BigDecimal(v);
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, d(expected).compareTo(actual), expected + " <> " + actual);
  }

  private static TfrCheck.FundRow row(String day, String tfr) {
    return new TfrCheck.FundRow(LocalDate.parse(day), d(tfr), false);
  }

  private static TfrCheck.Statement statement(int year, String value) {
    return new TfrCheck.Statement(year, LocalDate.of(year - 1, 12, 31), LocalDate.of(year, 12, 31), d(value), null,
        null, null, null);
  }

  private static TfrCheck.View check(Map<String, String> payslips, List<TfrCheck.FundRow> rows,
                                     List<TfrCheck.FundOther> others, TfrCheck.Statement... statements) {
    TreeMap<YearMonth, BigDecimal> tfr = new TreeMap<>();
    payslips.forEach((m, v) -> tfr.put(YearMonth.parse(m), d(v)));
    Set<YearMonth> months = new HashSet<>(tfr.keySet());
    return TfrCheck.of(tfr, months, rows, others, List.of(statements));
  }

  private static TfrCheck.Month month(TfrCheck.View v, String m) {
    return v.months().stream().filter(x -> x.month().equals(m)).findFirst().orElseThrow();
  }

  private static TfrCheck.Year year(TfrCheck.View v, int y) {
    return v.years().stream().filter(x -> x.year() == y).findFirst().orElseThrow();
  }

  @Test
  void theDecemberTfrReceivedInJanuaryIsTimingAndTheFeesDoNotTouchTheTfr() {
    TfrCheck.View v = check(
        Map.of("2030-10", "100.00", "2030-11", "100.00", "2030-12", "130.00", "2031-01", "105.00"),
        List.of(row("2030-11-30", "100.00"), row("2030-12-31", "100.00"), row("2031-01-31", "130.00"),
            row("2031-02-28", "105.00")),
        List.of(new TfrCheck.FundOther(LocalDate.parse("2031-02-28"), d("0"), d("0"), d("0"), d("10.00"))),
        statement(2030, "200.00"), statement(2031, "350.00"));
    assertEquals(1, v.usualLag());
    assertEquals(TfrCheck.MonthStatus.RECEIVED, month(v, "2030-12").status());
    assertEquals(1, month(v, "2030-12").lag());
    assertEquals(LocalDate.parse("2031-01-31"), month(v, "2030-12").fundDay());
    TfrCheck.Year y2030 = year(v, 2030);
    same("330.00", y2030.payslips());
    same("200.00", y2030.fund());
    same("130.00", y2030.toLaterYears());
    same("0", y2030.unexplained());
    TfrCheck.Year y2031 = year(v, 2031);
    same("105.00", y2031.payslips());
    same("235.00", y2031.fund());
    same("130.00", y2031.fromEarlierYears());
    same("0", y2031.unexplained());
    same("10.00", y2031.fees());
    same("350.00", y2031.value());
    same("0", v.unexplained());
    assertTrue(v.unmatched().isEmpty());
  }

  @Test
  void whatTheStatementsDoNotExplainIsShownNeverHidden() {
    TfrCheck.View v = check(
        Map.of("2030-01", "47.00", "2030-02", "100.00", "2030-03", "100.00", "2030-05", "100.00",
            "2030-06", "100.00", "2030-12", "100.00"),
        List.of(row("2030-03-31", "147.00"), // January and February together
            row("2030-04-30", "100.00"),
            row("2030-06-30", "99.00"), // May: another amount
            // June: nothing at the fund
            row("2030-10-31", "80.00")), // a month with no payslip
        List.of(), statement(2030, "500.00"));
    assertEquals(TfrCheck.MonthStatus.RECEIVED_TOGETHER, month(v, "2030-01").status());
    assertEquals(TfrCheck.MonthStatus.RECEIVED_TOGETHER, month(v, "2030-02").status());
    assertEquals(TfrCheck.MonthStatus.RECEIVED, month(v, "2030-03").status());
    TfrCheck.Month may = month(v, "2030-05");
    assertEquals(TfrCheck.MonthStatus.AMOUNT_DIFFERENT, may.status());
    same("-1.00", may.difference());
    assertEquals(TfrCheck.MonthStatus.MISSING, month(v, "2030-06").status());
    // December's TFR is due in January, after the last statement
    assertEquals(TfrCheck.MonthStatus.NOT_COVERED, month(v, "2030-12").status());
    assertEquals(1, v.unmatched().size());
    assertEquals(TfrCheck.RowStatus.NO_PAYSLIP, v.unmatched().getFirst().status());
    TfrCheck.Year y = year(v, 2030);
    same("547.00", y.payslips());
    same("426.00", y.fund());
    same("100.00", y.notCovered());
    same("80.00", y.noPayslip());
    // June (100) and May's cent (1): payslips - fund - not covered + no payslip
    same("101.00", y.unexplained());
    same("101.00", v.unexplained());
  }

  @Test
  void aMonthThatCanStillArriveAfterTheLastStatementIsNotCoveredNotMissing() {
    // two months late as a rule; on the last day November's arrives and October's not yet: it can come in January
    TfrCheck.View v = check(
        Map.of("2030-06", "100.00", "2030-07", "101.00", "2030-08", "102.00", "2030-09", "103.00",
            "2030-10", "104.00", "2030-11", "110.00"),
        List.of(row("2030-08-31", "100.00"), row("2030-09-30", "101.00"), row("2030-10-31", "102.00"),
            row("2030-11-30", "103.00"), row("2030-12-31", "110.00")),
        List.of(), statement(2030, "600.00"));
    assertEquals(2, v.usualLag());
    assertEquals(TfrCheck.MonthStatus.RECEIVED, month(v, "2030-11").status());
    assertEquals(1, month(v, "2030-11").lag());
    assertEquals(TfrCheck.MonthStatus.NOT_COVERED, month(v, "2030-10").status());
    same("104.00", year(v, 2030).notCovered());
    same("0", year(v, 2030).unexplained());
    same("0", v.unexplained());
    // three months late at most: a month whose latest day is still in the statements is missing
    TfrCheck.View w = check(Map.of("2030-06", "100.00", "2030-07", "101.00", "2030-08", "102.00",
            "2030-09", "103.00"),
        List.of(row("2030-08-31", "100.00"), row("2030-10-31", "102.00"), row("2030-11-30", "103.00")),
        List.of(), statement(2030, "300.00"));
    assertEquals(TfrCheck.MonthStatus.MISSING, month(w, "2030-07").status());
    same("101.00", w.unexplained());
  }

  @Test
  void aPendingRowIsTheMonthOfItsDay() {
    TfrCheck.View v = check(Map.of("2030-11", "100.00", "2030-12", "120.00"),
        List.of(row("2030-12-31", "100.00"), new TfrCheck.FundRow(LocalDate.parse("2030-12-31"), d("120.00"), true)),
        List.of(), statement(2030, "300.00"));
    assertEquals(TfrCheck.MonthStatus.RECEIVED, month(v, "2030-12").status());
    assertEquals(0, month(v, "2030-12").lag());
    same("120.00", year(v, 2030).pending());
    same("0", v.unexplained());
  }

  @Test
  void noStatementNoCheck() {
    assertNull(check(Map.of("2030-01", "1.00"), List.of(), List.of()));
  }
}
