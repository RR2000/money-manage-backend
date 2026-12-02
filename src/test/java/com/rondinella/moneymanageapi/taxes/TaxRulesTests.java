package com.rondinella.moneymanageapi.taxes;

import com.rondinella.moneymanageapi.taxes.TaxRules.Category;
import com.rondinella.moneymanageapi.taxes.TaxRules.Liability;
import com.rondinella.moneymanageapi.taxes.TaxRules.Manual;
import com.rondinella.moneymanageapi.taxes.TaxRules.Payment;
import com.rondinella.moneymanageapi.taxes.TaxRules.Regime;
import com.rondinella.moneymanageapi.taxes.TaxRules.Sale;
import com.rondinella.moneymanageapi.taxes.TaxRules.State;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The rules of the taxes on realised gains, on made-up sales and payments. */
class TaxRulesTests {

  private static final LocalDate DEC_2026 = LocalDate.of(2026, 12, 2);
  private static final LocalDate JUL_2027 = LocalDate.of(2027, 7, 15);

  private static Sale sale(String day, String source, Category category, String gain) {
    return new Sale(LocalDate.parse(day), source, category, new BigDecimal(gain));
  }

  private static Payment payment(long id, String day, String amount) {
    return new Payment(id, LocalDate.parse(day), new BigDecimal(amount), "Delega F24");
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  private static TaxRules.Ledger ledger(List<Sale> sales, List<Payment> payments, LocalDate today) {
    return TaxRules.ledger(sales, Map.of(), List.of(), payments, today);
  }

  @Test
  void ratesByCategoryAndYear() {
    same("0.26", TaxRules.rate(Category.SECURITIES, 2025));
    same("0.26", TaxRules.rate(Category.SECURITIES, 2026));
    same("0.26", TaxRules.rate(Category.CRYPTO, 2024));
    same("0.26", TaxRules.rate(Category.CRYPTO, 2025));
    same("0.33", TaxRules.rate(Category.CRYPTO, 2026));
    same("0.33", TaxRules.rate(Category.CRYPTO, 2030));
  }

  @Test
  void dueWithTheBalanceOfTheTaxReturnOn30JuneOfTheNextYear() {
    assertEquals(LocalDate.of(2027, 6, 30), TaxRules.dueDate(2026));
    assertEquals(LocalDate.of(2028, 6, 30), TaxRules.dueDate(2027));
  }

  @Test
  void gainsAndLossesOfTheSameYearAndCategoryAreNetted() {
    TaxRules.Ledger ledger = ledger(List.of(
        sale("2026-02-10", "DEGIRO", Category.SECURITIES, "1000"),
        sale("2026-05-10", "DEGIRO", Category.SECURITIES, "-400"),
        sale("2026-03-01", "BINANCE", Category.CRYPTO, "300"),
        sale("2026-04-01", "REVOLUT", Category.CRYPTO, "-100"),
        // a loss in another category does not offset: crypto and securities are apart
        sale("2027-01-10", "DEGIRO", Category.SECURITIES, "500")), List.of(), DEC_2026);
    List<Liability> list = ledger.liabilities();
    assertEquals(2, list.size(), "the 2027 sale is after today");
    Liability securities = list.get(0);
    assertEquals(Category.SECURITIES, securities.category());
    assertEquals(2026, securities.year());
    assertEquals(2, securities.sales());
    same("1000", securities.gains());
    same("-400", securities.losses());
    same("600", securities.net());
    same("156.00", securities.amount());
    assertEquals(LocalDate.of(2027, 6, 30), securities.dueDate());
    assertEquals(State.ACCRUING, securities.state());
    Liability crypto = list.get(1);
    assertEquals(Category.CRYPTO, crypto.category());
    same("200", crypto.net());
    // 33% from 2026
    same("66.00", crypto.amount());
    same("222.00", ledger.owedOn(DEC_2026));
  }

  @Test
  void aYearWithMoreLossesThanGainsOwesNothing() {
    TaxRules.Ledger ledger = ledger(List.of(
        sale("2026-02-10", "DEGIRO", Category.SECURITIES, "100"),
        sale("2026-05-10", "DEGIRO", Category.SECURITIES, "-400")), List.of(), DEC_2026);
    assertTrue(ledger.liabilities().isEmpty());
    // but in March, after the gain and before the loss, the tax was owed
    same("26.00", ledger.owedOn(LocalDate.of(2026, 3, 1)));
    same("0", ledger.owedOn(DEC_2026));
  }

  @Test
  void onlyFrom2026AndOnlyTheDeclarativeRegime() {
    List<Sale> sales = List.of(
        sale("2025-12-31", "DEGIRO", Category.SECURITIES, "1000"),
        sale("2026-01-02", "DEGIRO", Category.SECURITIES, "100"),
        sale("2026-01-02", "BANCA", Category.SECURITIES, "1000"),
        sale("2026-01-02", "WALLET", Category.CRYPTO, "100"));
    // a source without a setting is declarative; BANCA is administered: the bank withholds
    TaxRules.Ledger ledger = TaxRules.ledger(sales, Map.of("BANCA", Regime.ADMINISTERED), List.of(), List.of(),
        DEC_2026);
    assertEquals(2, ledger.liabilities().size());
    same("26.00", ledger.liabilities().get(0).amount());
    same("33.00", ledger.liabilities().get(1).amount());
    same("0", ledger.owedOn(LocalDate.of(2025, 12, 31)));
  }

  @Test
  void owedFromTheSaleOnTheRunningNetOfTheYear() {
    TaxRules.Ledger ledger = ledger(List.of(
        sale("2026-03-10", "DEGIRO", Category.SECURITIES, "100"),
        sale("2026-09-10", "DEGIRO", Category.SECURITIES, "100")), List.of(), DEC_2026);
    same("0", ledger.owedOn(LocalDate.of(2026, 3, 9)));
    same("26.00", ledger.owedOn(LocalDate.of(2026, 3, 10)));
    same("52.00", ledger.owedOn(LocalDate.of(2026, 9, 30)));
  }

  @Test
  void closedByTheF24PaymentOfAboutTheAmountAroundTheDueDate() {
    List<Sale> sales = List.of(sale("2026-03-10", "DEGIRO", Category.SECURITIES, "600"));
    // 156 due: 160 on 28 June matches; the one in March is too early, the one of 500 too different
    List<Payment> payments = List.of(payment(1, "2027-03-01", "156"), payment(2, "2027-06-28", "160"),
        payment(3, "2027-06-30", "500"));
    TaxRules.Ledger ledger = ledger(sales, payments, JUL_2027);
    Liability l = ledger.liabilities().getFirst();
    assertEquals(State.PAID, l.state());
    assertFalse(l.open());
    assertFalse(l.manual());
    assertEquals(LocalDate.of(2027, 6, 28), l.paidOn());
    assertEquals(2L, l.paymentId());
    assertEquals("Delega F24", l.paymentText());
    same("156.00", ledger.owedOn(LocalDate.of(2027, 6, 27)));
    same("0", ledger.owedOn(LocalDate.of(2027, 6, 28)));
    assertTrue(ledger.open().isEmpty());

    // before its year is over nothing is matched; without a payment it stays due after the due date
    assertEquals(State.ACCRUING, ledger(sales, payments, DEC_2026).liabilities().getFirst().state());
    Liability due = ledger(sales, List.of(payment(1, "2027-03-01", "156")), JUL_2027).liabilities().getFirst();
    assertEquals(State.DUE, due.state());
    assertNull(due.paidOn());
  }

  @Test
  void oneF24PaysTheLiabilitiesDueTheSameDayTogether() {
    List<Sale> sales = List.of(sale("2026-03-10", "DEGIRO", Category.SECURITIES, "600"),
        sale("2026-04-10", "BINANCE", Category.CRYPTO, "1000"));
    // 156 + 330 = 486
    TaxRules.Ledger ledger = ledger(sales, List.of(payment(7, "2027-07-01", "486.00")), JUL_2027);
    assertEquals(2, ledger.liabilities().size());
    ledger.liabilities().forEach(l -> {
      assertEquals(State.PAID, l.state());
      assertEquals(7L, l.paymentId());
    });
    same("0", ledger.owedOn(JUL_2027));
  }

  @Test
  void aPaymentClosesOneLiabilityOnly() {
    List<Sale> sales = List.of(sale("2026-03-10", "DEGIRO", Category.SECURITIES, "600"),
        sale("2026-04-10", "BINANCE", Category.CRYPTO, "472.73"));
    // both about 156: the single payment goes to one of them, the other stays due
    TaxRules.Ledger ledger = ledger(sales, List.of(payment(1, "2027-06-30", "156")), JUL_2027);
    assertEquals(1, ledger.open().size());
  }

  @Test
  void byHandPaidOnADayOrKeptOpen() {
    List<Sale> sales = List.of(sale("2026-03-10", "DEGIRO", Category.SECURITIES, "600"),
        sale("2026-04-10", "BINANCE", Category.CRYPTO, "1000"));
    List<Payment> payments = List.of(payment(1, "2027-06-30", "156"));
    TaxRules.Ledger ledger = TaxRules.ledger(sales, Map.of(),
        List.of(new Manual(2026, Category.SECURITIES, null), new Manual(2026, Category.CRYPTO,
            LocalDate.of(2027, 5, 20))), payments, JUL_2027);
    Liability securities = ledger.liabilities().get(0);
    assertEquals(State.DUE, securities.state(), "kept open: the payment is not matched");
    assertTrue(securities.manual());
    assertNull(securities.paymentId());
    Liability crypto = ledger.liabilities().get(1);
    assertEquals(State.PAID, crypto.state());
    assertTrue(crypto.manual());
    assertEquals(LocalDate.of(2027, 5, 20), crypto.paidOn());
    same("156.00", ledger.owedOn(JUL_2027));
  }

  @Test
  void aboutTheAmount() {
    assertTrue(TaxRules.about(new BigDecimal("110"), new BigDecimal("100")));
    assertFalse(TaxRules.about(new BigDecimal("111"), new BigDecimal("100")));
    // at least 5 euro on a small amount
    assertTrue(TaxRules.about(new BigDecimal("15"), new BigDecimal("10")));
    assertFalse(TaxRules.about(new BigDecimal("15.01"), new BigDecimal("10")));
  }

  @Test
  void latentTaxes() {
    // the losses of a position do not offset the gains of another
    same("26.00", TaxRules.latentSecurities(List.of(new BigDecimal("100"), new BigDecimal("-50"))));
    same("33.00", TaxRules.latentCrypto(new BigDecimal("100"), 2026));
    same("26.00", TaxRules.latentCrypto(new BigDecimal("100"), 2025));
    same("0", TaxRules.latentCrypto(new BigDecimal("-100"), 2026));
  }

  @Test
  void aTaxPaymentIsInTheTaxCategoryOrSaysF24() {
    assertTrue(Taxes.taxCategory("Tasse"));
    assertTrue(Taxes.taxCategory(" tasse "));
    assertFalse(Taxes.taxCategory("Tasse universitarie"));
    assertTrue(Taxes.taxPayment(true, "Pagamento"));
    assertTrue(Taxes.taxPayment(false, "Pagamento delega F24 del 30/06"));
    assertTrue(Taxes.taxPayment(false, "f24 online"));
    assertFalse(Taxes.taxPayment(false, "Bonifico a F245 SRL"));
    assertFalse(Taxes.taxPayment(false, null));
  }
}
