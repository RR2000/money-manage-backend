package com.rondinella.moneymanageapi.banktransactions.hype;

import com.rondinella.moneymanageapi.banktransactions.RevolutMerge;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Made-up Hype statements: the text of the pages, and a PDF drawn with it. No real data. */
public class HypeStatementTests {

  public static final List<String> PAGE_1 = List.of(
      "ESTRATTO CONTO",
      "Saldo contabile al 31/12/2019 100,00",
      "Data Valuta",
      "02/01/2020 02/01/2020 -12,50 PAGAMENTO POS BAR ESEMPIO",
      "TORINO",
      "05/01/2020 05/01/2020 1.000,00 BONIFICO DA MARIO ESEMPIO",
      "BCITITMM 12345678901234 CAUSALE PROVA",
      "Pagina 1");
  public static final List<String> PAGE_2 = List.of(
      "Data Valuta",
      "10/02/2020 10/02/2020 -87,50 ADDEBITO SDD ESEMPIO SPA IT60X0542811101000000123456",
      "Saldo contabile al 21/12/2020 1.000,00",
      "Pagina 2");

  @Test
  void movementsBalancesAndCleanDescriptions() {
    HypeStatement.Statement s = HypeStatement.parse(List.of(String.join("\n", PAGE_1), String.join("\n", PAGE_2)));
    assertEquals(LocalDate.of(2019, 12, 31), s.from());
    assertEquals(0, new BigDecimal("100.00").compareTo(s.opening()));
    assertEquals(LocalDate.of(2020, 12, 21), s.to());
    assertEquals(0, new BigDecimal("1000.00").compareTo(s.closing()));
    assertEquals(3, s.movements().size());
    assertEquals("PAGAMENTO POS BAR ESEMPIO TORINO", s.movements().get(0).description());
    assertEquals(0, new BigDecimal("1000.00").compareTo(s.movements().get(1).amount()));
    // the reference with the account number kept only as its letters; the IBAN out
    assertEquals("BONIFICO DA MARIO ESEMPIO BCITITMM CAUSALE PROVA", s.movements().get(1).description());
    assertEquals("ADDEBITO SDD ESEMPIO SPA", s.movements().get(2).description());
    assertTrue(s.adds(), "100 - 12.50 + 1000 - 87.50 = 1000");
  }

  @Test
  void aStatementThatDoesNotAddUpIsSaidSo() {
    List<String> wrong = PAGE_2.stream().map(l -> l.replace("1.000,00", "999,00")).toList();
    HypeStatement.Statement s = HypeStatement.parse(List.of(String.join("\n", PAGE_1), String.join("\n", wrong)));
    assertFalse(s.adds());
  }

  @Test
  void theRowsForTheMergeCarryTheRunningBalance() {
    HypeStatement.Statement s = HypeStatement.parse(List.of(String.join("\n", PAGE_1), String.join("\n", PAGE_2)));
    List<RevolutMerge.Row> rows = HypeImport.rows(List.of(s));
    assertEquals(3, rows.size());
    assertEquals("Current", rows.getFirst().product());
    assertEquals(0, new BigDecimal("87.50").compareTo(rows.get(0).balance()));
    assertEquals(0, new BigDecimal("1000.00").compareTo(rows.getLast().balance()));
    assertEquals(LocalDate.of(2020, 1, 2).atTime(12, 0), rows.getFirst().completed());
  }

  /** a PDF with these pages, one line of text under the other */
  public static byte[] pdf(List<List<String>> pages) throws Exception {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      for (List<String> lines : pages) {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
          float y = 750;
          for (String line : lines) {
            cs.beginText();
            cs.setFont(font, 9);
            cs.newLineAtOffset(40, y);
            cs.showText(line);
            cs.endText();
            y -= 14;
          }
        }
      }
      doc.save(out);
      return out.toByteArray();
    }
  }

  @Test
  void readFromAPdf() throws Exception {
    HypeStatement.Statement s = HypeStatement.read(pdf(List.of(PAGE_1, PAGE_2)));
    assertEquals(3, s.movements().size());
    assertTrue(s.adds());
    assertEquals("PAGAMENTO POS BAR ESEMPIO TORINO", s.movements().getFirst().description());
  }
}
