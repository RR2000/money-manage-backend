package com.rondinella.moneymanageapi.pension;

import com.rondinella.moneymanageapi.salary.PayslipFixtures;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The reader of a pension fund's yearly statement, on made-up statements drawn in the real layout. */
class PensionStatementPdfTests {

  private static void same(String expected, BigDecimal actual) {
    assertNotNull(actual, expected);
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " <> " + actual);
  }

  private static String text(byte[] pdf) throws Exception {
    try (PDDocument doc = Loader.loadPDF(pdf)) {
      PDFTextStripper s = new PDFTextStripper();
      s.setSortByPosition(true);
      s.setEndPage(3);
      return s.getText(doc);
    }
  }

  @Test
  void theYearItsTotalsItsUnitsAndEveryOperationByColumn() throws Exception {
    PensionStatementPdf.Statement s = PensionStatementPdf.read(PensionStatementFixtures.statement2022());
    assertEquals(2022, s.year());
    assertEquals("PREVIDENZA ESEMPIO", s.fund());
    assertEquals("Esempio Assicurazioni S.p.A.", s.provider());
    assertEquals(LocalDate.of(2021, 12, 31), s.startDay());
    same("50.00", s.startValue());
    assertEquals(LocalDate.of(2022, 12, 31), s.day());
    same("423.78", s.value());
    same("35.00", s.sinceStart().employee());
    same("0", s.sinceStart().employer());
    same("350.00", s.sinceStart().tfr());
    same("17.78", s.sinceStart().result());
    same("25.00", s.inYear().employee());
    same("8.78", s.inYear().result());
    same("0", s.inYear().withdrawn());
    assertEquals(1, s.holdings().size());
    assertEquals("LINEA ESEMPIO", s.holdings().getFirst().compartment());
    same("41.144", s.holdings().getFirst().units());
    same("10.300", s.holdings().getFirst().nav());
    same("423.78", s.holdings().getFirst().value());

    assertEquals(5, s.movements().size());
    PensionStatementPdf.Movement first = s.movements().getFirst();
    assertEquals(PensionStatementPdf.Kind.CONTRIBUTION, first.kind());
    assertEquals("contributo", first.label());
    assertEquals("LINEA ESEMPIO PRUDENTE", first.compartment());
    assertEquals(LocalDate.of(2022, 2, 28), first.day());
    same("150.00", first.tfr());
    same("10.00", first.fees());
    same("140.00", first.invested());
    same("0", first.employee());
    same("10.000", first.nav());
    same("14.000", first.units());
    PensionStatementPdf.Movement own = s.movements().get(3);
    same("25.00", own.employee());
    same("0", own.tfr());
    same("25.00", own.invested());
    PensionStatementPdf.Movement pending = s.movements().getLast();
    assertEquals(PensionStatementPdf.Kind.PENDING, pending.kind());
    assertEquals("movimenti non ancora investiti", pending.label());
    assertEquals(LocalDate.of(2022, 12, 31), pending.day());
    same("120.00", pending.tfr());
    same("0", pending.invested());
    assertNull(pending.nav());
    assertNull(pending.units());
    assertEquals(List.of(), s.problems());
  }

  @Test
  void operationsThatDoNotMakeTheTotalRowAreAProblem() throws Exception {
    PensionStatementFixtures.Spec good = PensionStatementFixtures.spec2023();
    List<PensionStatementFixtures.Op> ops = new ArrayList<>(good.ops());
    ops.remove(2);
    PensionStatementFixtures.Spec broken = new PensionStatementFixtures.Spec(good.year(), good.startValue(),
        good.value(), good.units(), good.nav(), good.employeeTotal(), good.employeeYear(), good.tfrTotal(),
        good.tfrYear(), good.resultTotal(), good.resultYear(), ops, good.totalEmployee(), good.totalTfr(),
        good.totalInvested());
    PensionStatementPdf.Statement s = PensionStatementPdf.read(PensionStatementFixtures.statement(broken));
    assertEquals(3, s.movements().size());
    assertFalse(s.problems().isEmpty());
    assertTrue(s.problems().stream().anyMatch(p -> p.startsWith("TFR")), s.problems().toString());
  }

  @Test
  void theMarkersTellAStatementFromAPayslipOrACertificate() throws Exception {
    assertTrue(PensionStatementPdf.is(text(PensionStatementFixtures.statement2022())));
    assertFalse(PensionStatementPdf.is(text(PayslipFixtures.march())));
    assertFalse(PensionStatementPdf.is(text(PayslipFixtures.certificate2025())));
    assertThrows(IllegalArgumentException.class, () -> PensionStatementPdf.read(PayslipFixtures.march()));
  }
}
