package com.rondinella.moneymanageapi.categories;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Recurring payments found in synthetic movements: cadence, similar amounts, stopped ones, the text for the rule. */
class RecurringPaymentsTests {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

  private static void add(List<RecurringPayments.Payment> to, String description, LocalDate day, String amount) {
    to.add(new RecurringPayments.Payment(RecurringPayments.key(description), "Conto", "EUR", day,
        new BigDecimal(amount), description));
  }

  @Test
  void monthlyBimonthlyAndYearlyAreFoundTheRestIsNot() {
    List<RecurringPayments.Payment> p = new ArrayList<>();
    for (int m = 0; m < 10; m++) {
      add(p, "Addebito SEPA STREAMCO srl rif " + (1000 + m), TODAY.minusMonths(10 - m).withDayOfMonth(5), "12.99");
    }
    // electricity every two months, amounts that vary
    String[] power = {"80.10", "95.40", "61.00", "120.30", "88.00"};
    for (int i = 0; i < power.length; i++) {
      add(p, "SDD ENERGIA LUCE spa fattura " + (i * 7) + " novembre", TODAY.minusMonths(10 - 2L * i).withDayOfMonth(20),
          power[i]);
    }
    // a yearly insurance: two payments are enough
    add(p, "Polizza AUTO assicura 2025", TODAY.minusMonths(13), "410.00");
    add(p, "Polizza AUTO assicura 2026", TODAY.minusMonths(1), "432.00");
    // a monthly one that stopped half a year ago
    for (int m = 0; m < 6; m++) {
      add(p, "GYM club monthly", TODAY.minusMonths(14 - m), "30.00");
    }
    // one-offs and irregular ones
    add(p, "Ristrutturazione bagno", TODAY.minusMonths(3), "4500.00");
    add(p, "Supermercato", TODAY.minusDays(40), "50.00");
    add(p, "Supermercato", TODAY.minusDays(33), "12.00");
    add(p, "Supermercato", TODAY.minusDays(2), "85.00");

    List<RecurringPayments.Suggestion> s = RecurringPayments.suggest(TODAY, p);
    assertEquals(List.of("Addebito Sepa Streamco Srl Rif", "Sdd Energia Luce Spa Fattura", "Polizza Auto Assicura"),
        s.stream().map(RecurringPayments.Suggestion::name).toList());
    assertEquals(FixedCosts.Cadence.MONTHLY, s.get(0).cadence());
    assertEquals(new BigDecimal("12.99"), s.get(0).average());
    assertEquals(10, s.get(0).payments());
    assertEquals(3, s.get(0).lastDates().size());
    assertTrue(s.get(0).lastDates().get(0).isAfter(s.get(0).lastDates().get(1)), "newest first");
    assertEquals(FixedCosts.Cadence.BIMONTHLY, s.get(1).cadence());
    assertEquals(new BigDecimal("88.00"), s.get(1).last());
    assertEquals(FixedCosts.Cadence.ANNUAL, s.get(2).cadence());
    assertEquals("polizza auto assicura", s.get(2).pattern());
  }

  @Test
  void amountsTooDifferentAreNotAFixedCost() {
    List<RecurringPayments.Payment> p = new ArrayList<>();
    String[] amounts = {"10", "300", "15", "700", "12", "900"};
    for (int m = 0; m < amounts.length; m++) {
      add(p, "Bonifico a MARIO", TODAY.minusMonths(6 - m), amounts[m]);
    }
    assertEquals(0, RecurringPayments.suggest(TODAY, p).size());
  }

  @Test
  void theKeyAndTheTextOfTheRule() {
    assertEquals("pagamento pos amazon prime", RecurringPayments.key("PAGAMENTO POS 12/03 AMAZON.IT*PRIME ottobre"));
    assertEquals("amazon.it*prime", RecurringPayments.pattern(List.of("Pagamento POS 12/03 AMAZON.IT*PRIME 123",
        "Pagamento POS 15/04 AMAZON.IT*PRIME 456"), "pagamento pos amazon prime"));
    assertEquals("netflix.com", RecurringPayments.pattern(List.of("NETFLIX.COM 0123", "netflix.com 9876"), "netflix com"));
    assertNull(RecurringPayments.pattern(List.of("ab 1", "cd 2"), "ab"));
    assertEquals("Enel Energia", RecurringPayments.name("enel energia"));
  }
}
