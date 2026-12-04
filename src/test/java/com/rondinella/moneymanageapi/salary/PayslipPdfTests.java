package com.rondinella.moneymanageapi.salary;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Made-up payslips and a certificate (see {@link PayslipFixtures}) read by position. */
class PayslipPdfTests {

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " <> " + actual);
  }

  @Test
  void aMonthWithItsLinesTotalsTaxesAndTfr() throws Exception {
    PayslipPdf.Slip s = PayslipPdf.read(PayslipFixtures.march());
    assertEquals("ESEMPIO SERVIZI S.R.L", s.employer());
    assertEquals(2026, s.year());
    assertEquals(3, s.month());
    assertFalse(s.thirteenth());
    assertEquals(LocalDate.of(2026, 3, 27), s.payDay());
    same("2130.00", s.gross());
    same("433.75", s.deductions());
    same("1696.25", s.net());
    same("1934.25", s.taxable());
    same("300.00", s.incomeTax());
    same("95.75", s.social());
    same("30.00", s.localTax("regionale"));
    same("8.00", s.localTax("comunale"));
    same("150.00", s.tfrToFund());
    same("0", s.tfrToTreasury());
    same("450.00", s.tfrFundYear());
    same("30.00", s.earnings(PayslipPdf.Category.OVERTIME));
    same("100.00", s.earnings(PayslipPdf.Category.BONUS));
    assertTrue(s.problems().isEmpty(), s.problems().toString());
    assertEquals(9, s.lines().size());
    PayslipPdf.Line first = s.lines().getFirst();
    assertEquals("AA001", first.code());
    assertEquals("Retribuzione", first.description());
    assertEquals(PayslipPdf.Category.BASE, first.category());
    same("21.00", first.quantity());
    PayslipPdf.Line inps = s.lines().get(5);
    assertEquals(PayslipPdf.Section.SOCIAL, inps.section());
    assertEquals("INPS-FPLD/IVS c/DIP", inps.description());
    same("9.190", inps.rate());
    same("2130.00", inps.base());
  }

  @Test
  void decemberWithTheYearEndAdjustmentAndTheLocalTaxesDue() throws Exception {
    PayslipPdf.Slip s = PayslipPdf.read(PayslipFixtures.december());
    assertEquals(12, s.month());
    assertTrue(s.problems().isEmpty(), s.problems().toString());
    same("270.00", s.incomeTax());
    same("280.00", s.localTaxDue("regionale", 2025));
    same("70.00", s.localTaxDue("comunale", 2025));
    assertNull(s.localTaxDue("regionale", 2024));
    same("0", s.localTax("regionale"));
  }

  @Test
  void theThirteenthMonthIsAPayslipOfItsOwn() throws Exception {
    PayslipPdf.Slip s = PayslipPdf.read(PayslipFixtures.thirteenth());
    assertTrue(s.thirteenth());
    assertEquals(2025, s.year());
    assertEquals(12, s.month());
    same("2000.00", s.earnings(PayslipPdf.Category.THIRTEENTH));
    same("1500.00", s.net());
    assertTrue(s.problems().isEmpty(), s.problems().toString());
  }

  @Test
  void linesThatDoNotMakeTheTotalsAreSaid() throws Exception {
    PayslipPdf.Slip s = PayslipPdf.read(PayslipFixtures.notAddingUp());
    assertEquals(1, s.problems().stream().filter(p -> p.startsWith("EARNINGS")).count(), s.problems().toString());
  }

  @Test
  void notAPayslip() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> PayslipPdf.read(PayslipFixtures.certificate2025()));
  }

  @Test
  void aCertificateByItsBoxes() throws Exception {
    TaxCertificatePdf.Certificate c = TaxCertificatePdf.read(PayslipFixtures.certificate2025());
    assertEquals(2025, c.year());
    same("26000.00", c.income());
    same("3000.00", c.incomeTax());
    same("280.00", c.regionalTax());
    same("25.00", c.municipalAdvance());
    same("70.00", c.municipalBalance());
    same("24.00", c.municipalNextAdvance());
    same("95.00", c.municipalTax());
    same("26500.00", c.socialTaxable());
    same("2450.00", c.socialEmployee());
    assertThrows(IllegalArgumentException.class, () -> TaxCertificatePdf.read(PayslipFixtures.march()));
  }

  @Test
  void italianAmounts() {
    same("1234.56", PayslipPdf.number("1.234,56"));
    same("-12.50", PayslipPdf.number("12,50-"));
    same("9999.99", PayslipPdf.number("9999.99"));
    same("95.23810", PayslipPdf.number("95,23810"));
  }
}
