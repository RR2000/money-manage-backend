package com.rondinella.moneymanageapi.banktransactions;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A Revolut statement merged into an account: the two file formats and the plan. Made-up rows only. */
class RevolutMergeTests {

  private static final String STATEMENT = String.join("\n",
      "Current Accounts Summaries,,,,,,,",
      "Personal Account (EUR),,,,,,,",
      "Closing balance,€846.99,,,,,,",
      "---------,,,,,,,",
      "Current Accounts Transaction Statements,,,,,,,",
      "Personal Account (EUR),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees",
      "\"Aug 20, 2021\",Top-up by *0000,Top up,€100.00,€100.00,€0.00,€0.00,€0.00",
      "\"Sep 2, 2021\",Distributore Esempio,Merchant,-€9.42,€90.58,€0.00,€0.00,€0.00",
      "\"Oct 14, 2025\",Negozio Esempio,Merchant,\"-€1,015.48\",€200.00,€0.00,€0.00,€0.50",
      "Total,,,€90.58,,€0.00,€0.00,€0.50",
      "---------,,,,,,,",
      "Personal Account (NOK),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Money in/out,Balance,Balance,Fees,Fees",
      "\"Jan 25, 2022\",Kafe Esempio,Merchant,-€9.86,-100.00 NOK,€0.00,0.00 NOK,€0.00,0.00 NOK",
      "Bills (EUR),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees",
      "\"Dec 28, 2023\",To pocket EUR Bills from EUR,Transfers,€450.00,€450.00,€0.00,€0.00,€0.00");

  @Test
  void theStatementWithSections() throws Exception {
    List<RevolutMerge.Row> rows = RevolutMerge.parse(STATEMENT);
    assertEquals(5, rows.size());
    RevolutMerge.Row first = rows.getFirst();
    assertEquals("Personal Account (EUR)", first.product());
    assertEquals("EUR", first.currency());
    assertEquals(LocalDateTime.of(2021, 8, 20, 12, 0), first.completed());
    assertEquals(0, new BigDecimal("100.00").compareTo(first.amount()));
    assertEquals(0, new BigDecimal("-1015.48").compareTo(rows.get(2).amount()));
    assertEquals(0, new BigDecimal("0.50").compareTo(rows.get(2).fee()));
    RevolutMerge.Row nok = rows.get(3);
    assertEquals("NOK", nok.currency());
    assertEquals(0, new BigDecimal("-100.00").compareTo(nok.amount()), "the amount in the currency of the section");
    assertEquals("Bills (EUR)", rows.get(4).product());
    assertEquals(0, new BigDecimal("450.00").compareTo(rows.get(4).balance()), "the balance after the row");
  }

  @Test
  void thePlainExport() throws Exception {
    String csv = String.join("\n",
        "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance",
        "CARD_PAYMENT,Current,2026-03-01 10:00:00,2026-03-02 09:00:00,Negozio Esempio,-12.50,0.00,EUR,COMPLETED,100",
        "CARD_PAYMENT,Current,2026-03-03 10:00:00,,Negozio Esempio,-7.00,0.00,EUR,REVERTED,100");
    List<RevolutMerge.Row> rows = RevolutMerge.parse(csv);
    assertEquals(2, rows.size());
    assertEquals("Current", rows.getFirst().product());
    assertEquals(LocalDateTime.of(2026, 3, 2, 9, 0), RevolutMerge.dayOf(rows.getFirst()));
  }

  private static RevolutMerge.Row row(int line, String day, String description, String amount) {
    LocalDateTime at = LocalDateTime.parse(day + "T12:00:00");
    return new RevolutMerge.Row(line, "", "Personal Account (EUR)", at, at, description, new BigDecimal(amount),
        BigDecimal.ZERO, "EUR", "COMPLETED", null);
  }

  @Test
  void thereMissingOrToLookAtByHand() {
    List<RevolutMerge.Row> rows = List.of(
        row(1, "2026-03-01", "Negozio Esempio", "-12.50"),        // the bank has it a day later
        row(2, "2021-09-02", "Distributore Esempio", "-9.42"),     // older than the bank data: missing
        row(3, "2026-04-05", "To pocket EUR Spare from EUR", "-10.00"),
        row(4, "2026-04-05", "To pocket EUR Spare from EUR", "-10.00"), // two the same, one in the account
        new RevolutMerge.Row(5, "", "Bills (EUR)", LocalDateTime.parse("2026-04-06T12:00:00"),
            LocalDateTime.parse("2026-04-06T12:00:00"), "x", new BigDecimal("-1"), BigDecimal.ZERO, "EUR", "COMPLETED", null),
        new RevolutMerge.Row(6, "", "Personal Account (EUR)", LocalDateTime.parse("2026-04-07T12:00:00"),
            LocalDateTime.parse("2026-04-07T12:00:00"), "y", new BigDecimal("-3"), BigDecimal.ZERO, "EUR", "REVERTED", null));
    List<RevolutMerge.Existing> existing = List.of(
        new RevolutMerge.Existing(10, LocalDateTime.parse("2026-03-02T08:00:00"), "NEGOZIO ESEMPIO MILANO", new BigDecimal("-12.50"), "EUR"),
        new RevolutMerge.Existing(11, LocalDateTime.parse("2026-04-05T09:00:00"), "To EUR Spare", new BigDecimal("-10.00"), "EUR"),
        new RevolutMerge.Existing(12, LocalDateTime.parse("2026-05-01T09:00:00"), "Altro", new BigDecimal("-12.50"), "EUR"));
    RevolutMerge.Plan plan = RevolutMerge.plan(rows, existing, "Personal Account (EUR)");
    assertEquals(1, plan.matched().size());
    assertEquals(10L, plan.matched().get(rows.getFirst()));
    assertEquals(List.of(rows.get(1)), plan.fresh());
    assertEquals(List.of(rows.get(2), rows.get(3)), plan.ambiguous());
    assertEquals(1, plan.skipped().get("product Bills (EUR)"));
    assertEquals(1, plan.skipped().get("REVERTED"));
  }

  @Test
  void twoCalendarDaysWhateverTheHour() {
    // the statement has only the day (noon); the bank has the movement two days later in the evening, or two days
    // before early in the morning: the same movement. Three days apart: not.
    List<RevolutMerge.Row> rows = List.of(row(1, "2026-03-01", "Negozio Esempio", "-12.50"),
        row(2, "2026-03-10", "Bar Esempio", "-3.20"), row(3, "2026-03-20", "Edicola Esempio", "-2.00"));
    List<RevolutMerge.Existing> existing = List.of(
        new RevolutMerge.Existing(10, LocalDateTime.parse("2026-03-03T21:30:00"), "NEGOZIO ESEMPIO", new BigDecimal("-12.50"), "EUR"),
        new RevolutMerge.Existing(11, LocalDateTime.parse("2026-03-08T06:10:00"), "BAR ESEMPIO", new BigDecimal("-3.20"), "EUR"),
        new RevolutMerge.Existing(12, LocalDateTime.parse("2026-03-23T08:00:00"), "EDICOLA ESEMPIO", new BigDecimal("-2.00"), "EUR"));
    RevolutMerge.Plan plan = RevolutMerge.plan(rows, existing, "Personal Account (EUR)");
    assertEquals(10L, plan.matched().get(rows.get(0)));
    assertEquals(11L, plan.matched().get(rows.get(1)));
    assertEquals(List.of(rows.get(2)), plan.fresh());
  }

  @Test
  void theInterestOfASavingsAccount() throws Exception {
    String csv = String.join("\n",
        "Instant Access Savings  (EUR),,,,,,,",
        "Transaction statement (only interest received),,,,,,,",
        "Date,Description,Gross rate,Gross interest,Taxes withheld,Other taxes,Fees,Net interest",
        "7/9/25,\"Net Interest Paid to 'Savings Esempio' for Jul 9, 2025\",1.5%,€0.47,€0.12,€0.00,€0.00,€0.35",
        "11/30/26,\"Net Interest Paid to 'Savings Esempio' for Nov 30, 2026\",2.25%,€0.84,€0.22,€0.00,€0.00,€0.62",
        "Total,,,€1.31,€0.34,€0.00,€0.00,€0.97");
    List<RevolutMerge.Row> rows = RevolutMerge.parse(csv);
    assertEquals(2, rows.size());
    assertEquals("Instant Access Savings (EUR)", rows.getFirst().product());
    assertEquals(LocalDateTime.of(2025, 7, 9, 12, 0), rows.getFirst().completed());
    assertEquals(0, new BigDecimal("0.35").compareTo(rows.getFirst().amount()), "the net interest");
    assertEquals(LocalDateTime.of(2026, 11, 30, 12, 0), rows.get(1).completed());
  }

  /** a made-up savings statement as Revolut exports it: the header twice, money in and out apart, thousands with commas */
  static final String SAVINGS = String.join("\n",
      "\uFEFFDate,Description,Gross Interest Rate Earned,Money in,Money out,Balance",
      "",
      "Date,Description,Gross Interest Rate Earned,Money in,Money out,Balance",
      "\"Jul 8, 2025\",Deposit to 'Savings Esempio',,\"€11,500.00\",,\"€11,500.00\"",
      "\"Jul 9, 2025\",\"Net Interest Paid to 'Savings Esempio' for Jul 9, 2025\",1.50%,€0.35,,\"€11,500.35\"",
      "\"Jul 10, 2025\",\"Net Interest Paid to 'Savings Esempio' for Jul 10, 2025\",1.50%,€0.35,,\"€11,500.70\"",
      "\"Jul 10, 2025\",Withdrawal from 'Savings Esempio',,,\"€1,000.00\",\"€10,500.70\"");

  @Test
  void aSavingsStatement() throws Exception {
    List<RevolutMerge.Row> rows = RevolutMerge.parse(SAVINGS);
    assertEquals(4, rows.size());
    assertEquals(RevolutMerge.SAVINGS_PRODUCT, rows.getFirst().product());
    assertEquals(0, new BigDecimal("11500.00").compareTo(rows.getFirst().amount()));
    assertEquals(0, new BigDecimal("-1000.00").compareTo(rows.get(3).amount()), "money out");
    assertEquals(0, new BigDecimal("10500.70").compareTo(rows.get(3).balance()));
    assertEquals(LocalDateTime.of(2025, 7, 9, 12, 0), rows.get(1).completed());
    // the same file read with the wrong encoding: the euro sign as "â‚¬", the BOM as "ï»¿"
    List<RevolutMerge.Row> wrong = RevolutMerge.parse(SAVINGS.replace("€", "â‚¬").replace("\uFEFF", "ï»¿"));
    assertEquals(4, wrong.size());
    assertEquals(0, new BigDecimal("11500.35").compareTo(wrong.get(1).balance()));
  }

  @Test
  void theInterestOfADayIsNeverTheOneOfAnotherDay() throws Exception {
    // the account has the interest of July 9 only; July 10 has the same amount, one day later: it is missing, not
    // ambiguous, because each says the day it is for
    List<RevolutMerge.Row> rows = RevolutMerge.parse(SAVINGS);
    List<RevolutMerge.Existing> existing = List.of(
        new RevolutMerge.Existing(20, LocalDateTime.parse("2025-07-09T12:00:00"),
            "Net Interest Paid to 'Savings Esempio' for Jul 9, 2025", new BigDecimal("0.35"), "EUR"));
    RevolutMerge.Plan plan = RevolutMerge.plan(rows, existing, RevolutMerge.SAVINGS_PRODUCT);
    assertEquals(20L, plan.matched().get(rows.get(1)));
    assertEquals(List.of(rows.get(0), rows.get(2), rows.get(3)), plan.fresh());
    assertEquals(List.of(), plan.ambiguous());
    assertEquals("Jul 9, 2025", RevolutMerge.forDay("Net Interest Paid to 'X' for Jul 9, 2025"));
    assertNull(RevolutMerge.forDay("Deposit to 'X'"));
  }

  @Test
  void identicalRowsOfADayAreFoundOneByOneWhenTheStatementComesAgain() throws Exception {
    // two equal deposits on the same day, both already in the account: each finds one, nothing new, nothing ambiguous
    String twice = SAVINGS + "\n\"Jul 10, 2025\",Deposit to 'Savings Esempio',,\"€100.00\",,\"€10,600.70\""
        + "\n\"Jul 10, 2025\",Deposit to 'Savings Esempio',,\"€100.00\",,\"€10,700.70\"";
    List<RevolutMerge.Row> rows = RevolutMerge.parse(twice);
    List<RevolutMerge.Existing> existing = List.of(
        new RevolutMerge.Existing(30, LocalDateTime.parse("2025-07-10T12:00:00"), "Deposit to 'Savings Esempio'",
            new BigDecimal("100.00"), "EUR"),
        new RevolutMerge.Existing(31, LocalDateTime.parse("2025-07-10T12:00:00"), "Deposit to 'Savings Esempio'",
            new BigDecimal("100.00"), "EUR"));
    RevolutMerge.Plan plan = RevolutMerge.plan(rows, existing, RevolutMerge.SAVINGS_PRODUCT);
    assertEquals(30L, plan.matched().get(rows.get(4)));
    assertEquals(31L, plan.matched().get(rows.get(5)));
    assertEquals(List.of(), plan.ambiguous());
    assertEquals(4, plan.fresh().size());
  }

  @Test
  void theSameInterestOnTwoDaysGoesToTheSameDay() throws Exception {
    // the account has the interest of both days already: each row is its own day's, nothing new, nothing ambiguous
    List<RevolutMerge.Row> rows = RevolutMerge.parse(SAVINGS);
    List<RevolutMerge.Existing> existing = List.of(
        new RevolutMerge.Existing(20, LocalDateTime.parse("2025-07-09T12:00:00"), "Net Interest Paid to 'Savings Esempio'", new BigDecimal("0.35"), "EUR"),
        new RevolutMerge.Existing(21, LocalDateTime.parse("2025-07-10T12:00:00"), "Net Interest Paid to 'Savings Esempio'", new BigDecimal("0.35"), "EUR"));
    RevolutMerge.Plan plan = RevolutMerge.plan(rows, existing, RevolutMerge.SAVINGS_PRODUCT);
    assertEquals(20L, plan.matched().get(rows.get(1)));
    assertEquals(21L, plan.matched().get(rows.get(2)));
    assertEquals(List.of(rows.get(0), rows.get(3)), plan.fresh());
    assertEquals(List.of(), plan.ambiguous());
  }
}
