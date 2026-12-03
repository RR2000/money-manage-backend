package com.rondinella.moneymanageapi.savings;

import com.rondinella.moneymanageapi.banktransactions.BankTransaction.DerivedKind;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The rows of a derived account in time: corrections to the real balances and the estimated monthly interest. */
class DerivedTimelineTests {

  private static DerivedAccounts.Row row(String at, String amount, DerivedKind kind) {
    return new DerivedAccounts.Row(LocalDateTime.parse(at), new BigDecimal(amount), kind, kind.name(), null);
  }

  private static DerivedAccountBalance real(String day, String balance) {
    DerivedAccountBalance b = new DerivedAccountBalance();
    b.setDay(LocalDate.parse(day));
    b.setBalance(new BigDecimal(balance));
    return b;
  }

  @Test
  void fromItsStatementTheAccountIsTheStatement() {
    // the estimate until July 7, then the statement (its rows are the account's own, kind null): no correction and no
    // estimated interest from the statement's first day; the running balance brought to the statement's opening
    List<DerivedAccounts.Row> out = DerivedAccounts.timeline(List.of(
            row("2025-06-01T00:00:00", "300", DerivedKind.OPENING),
            new DerivedAccounts.Row(LocalDateTime.parse("2025-07-08T12:00:00"), new BigDecimal("11500"), null, "Deposit", null),
            new DerivedAccounts.Row(LocalDateTime.parse("2025-07-09T12:00:00"), new BigDecimal("0.35"), null, "Interest", null)),
        List.of(real("2025-07-20", "99999")), new BigDecimal("2.4"), LocalDate.parse("2025-09-15"),
        LocalDate.parse("2025-07-08"), BigDecimal.ZERO);
    // June: the opening and its estimated interest (300 * 2.4 / 1200 = 0.60); July 8: back to the statement's 0
    assertEquals(List.of("OPENING 300", "INTEREST 0.6", "CORRECTION -300.6", "null 11500", "null 0.35"),
        out.stream().map(x -> x.kind() + " " + x.amount().stripTrailingZeros().toPlainString()).toList());
  }

  @Test
  void interestAtTheEndOfEveryCompleteMonth() {
    List<DerivedAccounts.Row> out = DerivedAccounts.timeline(List.of(
            row("2026-01-01T00:00:00", "1000", DerivedKind.OPENING),
            row("2026-01-10T10:00:00", "500", DerivedKind.MIRROR),
            row("2026-02-03T10:00:00", "-100", DerivedKind.MIRROR)),
        List.of(), new BigDecimal("2.4"), LocalDate.parse("2026-03-15"));
    // January 1500 * 2.4 / 1200 = 3.00; February (1503 - 100) * 0.002 = 2.806 -> 2.81; March not complete
    assertEquals(5, out.size());
    assertEquals(DerivedKind.INTEREST, out.get(2).kind());
    assertEquals(new BigDecimal("3.00"), out.get(2).amount());
    assertEquals(LocalDateTime.parse("2026-01-31T23:59:59"), out.get(2).at());
    assertEquals(new BigDecimal("2.81"), out.get(4).amount());
  }

  @Test
  void aRealBalanceCorrectsAndTheInterestGoesOnFromIt() {
    List<DerivedAccounts.Row> out = DerivedAccounts.timeline(List.of(
            row("2026-01-01T00:00:00", "1000", DerivedKind.OPENING)),
        List.of(real("2026-01-20", "1200")), new BigDecimal("1.2"), LocalDate.parse("2026-02-10"));
    assertEquals(3, out.size());
    assertEquals(DerivedKind.CORRECTION, out.get(1).kind());
    assertEquals(new BigDecimal("200"), out.get(1).amount());
    assertEquals(LocalDateTime.parse("2026-01-20T23:59:59"), out.get(1).at());
    assertEquals(new BigDecimal("1.20"), out.get(2).amount(), "1200 * 1.2 / 1200");
  }

  @Test
  void noRateNoInterestAndNothingWithoutRows() {
    assertEquals(1, DerivedAccounts.timeline(List.of(row("2026-01-01T00:00:00", "10", DerivedKind.OPENING)),
        List.of(), null, LocalDate.parse("2026-06-01")).size());
    assertEquals(0, DerivedAccounts.timeline(List.of(), List.of(), new BigDecimal("2"), LocalDate.parse("2026-06-01"))
        .size());
  }

  @Test
  void theTransfersAreFoundByText() {
    assertEquals(true, DerivedAccounts.matches(List.of("eur savings"), "To EUR Savings"));
    assertEquals(false, DerivedAccounts.matches(List.of("eur savings"), "Coffee"));
    assertEquals(List.of("a b c", "d e f"), DerivedAccounts.patterns(" a b c \n\nd e f"));
  }

  @Test
  void theRowsOfTheAccountItselfCountToo() {
    // the real interest of a statement (kind null): no estimate (no rate), and the real balance needs no correction
    List<DerivedAccounts.Row> out = DerivedAccounts.timeline(List.of(
            row("2026-01-01T00:00:00", "1000", DerivedKind.OPENING),
            new DerivedAccounts.Row(LocalDateTime.parse("2026-01-02T12:00:00"), new BigDecimal("0.35"), null, "Net interest", null),
            new DerivedAccounts.Row(LocalDateTime.parse("2026-01-03T12:00:00"), new BigDecimal("0.15"), null, "Net interest", null)),
        List.of(real("2026-01-20", "1000.50")), BigDecimal.ZERO, LocalDate.parse("2026-02-10"));
    assertEquals(3, out.size());
    assertEquals(null, out.get(1).kind());
  }
}
