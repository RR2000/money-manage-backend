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

  @Test
  void owedFromTheDayTheMoneyArrived() {
    Debt d = loan("5");
    d.setDisbursedOn(LocalDate.of(2026, 1, 17));
    same("0", Schedule.balance(d, LocalDate.of(2026, 1, 16)));
    same("20000.00", Schedule.balance(d, LocalDate.of(2026, 1, 17)));
    same("20000.00", Schedule.balance(d, LocalDate.of(2026, 3, 14)));
    same("19705.91", Schedule.balance(d, LocalDate.of(2026, 3, 15)));
  }

  private static com.rondinella.moneymanageapi.banktransactions.BankTransaction move(String day, String amount, String text) {
    var t = new com.rondinella.moneymanageapi.banktransactions.BankTransaction();
    t.setDatetime(java.sql.Timestamp.valueOf(day + " 10:00:00"));
    t.setAmount(new BigDecimal(amount));
    t.setDescription(text);
    t.setSource(com.rondinella.moneymanageapi.banktransactions.BankTransaction.Source.BANK);
    return t;
  }

  @Test
  void aCreditFollowsTheMoneyGivenAndRepaid() {
    OtherAsset credit = new OtherAsset();
    credit.setId(7L);
    credit.setKind("RECEIVABLE");
    credit.setGivenText("Prestito a Esempio | Concessionaria Esempio");
    credit.setRepaidText("restituzione rata|rimborso eccedenza");
    var moves = java.util.List.of(
        move("2025-10-30", "-500", "Concessionaria Esempio acconto"),
        move("2026-01-14", "-3500", "Prestito a Esempio 1a tranche To Mario"),
        // the same text, money in from an own savings pocket: not given
        move("2026-01-14", "3500", "Prestito a Esempio 1a tranche From Savings"),
        move("2026-02-08", "-19000", "Prestito a Esempio 2a tranche"),
        move("2026-03-03", "502.22", "Restituzione rata prestito"),
        // an overpayment sent back raises the credit again
        move("2026-03-05", "-41.24", "Rimborso eccedenza rate"),
        move("2026-03-06", "-30", "Pizza"));
    var credits = CreditMovements.of(java.util.List.of(credit), moves);
    same("0", Schedule.valueOn(credit, Map.of(), credits, LocalDate.of(2025, 10, 1)));
    same("500", Schedule.valueOn(credit, Map.of(), credits, LocalDate.of(2025, 12, 31)));
    same("4000", Schedule.valueOn(credit, Map.of(), credits, LocalDate.of(2026, 1, 20)));
    CreditMovements.Sums today = CreditMovements.on(credits.get(7L), LocalDate.of(2026, 4, 1));
    same("23000", today.given());
    same("460.98", today.repaid());
    same("22539.02", today.left());
  }

  @Test
  void moneyLentOnALoanComesBackAsPrincipalAndInterest() {
    // borrowed 20000 and lent on to the parents; they pay the instalments: only the principal lowers the credit
    Debt d = loan("5");
    d.setDisbursedOn(LocalDate.of(2026, 1, 10));
    OtherAsset credit = new OtherAsset();
    credit.setId(8L);
    credit.setKind("RECEIVABLE");
    credit.setFollowsDebtId(1L);
    credit.setGivenText("prestito a esempio");
    credit.setRepaidText("restituzione rata");
    var moves = java.util.List.of(
        move("2026-01-12", "-20000", "Prestito a esempio"),
        move("2026-03-16", "377.42", "Restituzione rata 1"),
        move("2026-04-16", "377.42", "Restituzione rata 2"));
    var credits = CreditMovements.of(java.util.List.of(credit), moves, Map.of(1L, d));
    // two instalments paid: what is left of the credit is what is left of the debt
    CreditMovements.Sums s = CreditMovements.on(credits.get(8L), LocalDate.of(2026, 4, 20));
    same(Schedule.balance(d, LocalDate.of(2026, 4, 20)).toPlainString(), s.left());
    same("754.84", s.repaid().add(s.interest()));
    // the third is due on 15/05 and not paid: the credit shows the arrears (above the debt)
    CreditMovements.Sums late = CreditMovements.on(credits.get(8L), LocalDate.of(2026, 5, 20));
    assertEquals(1, late.left().compareTo(Schedule.balance(d, LocalDate.of(2026, 5, 20))));
    same(s.left().toPlainString(), late.left());
  }
}
