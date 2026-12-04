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
      // the markers of a yearly statement: the brand and the bank behind it
      "Hype - Banca Sella S.p.A.",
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

  /**
   * A made-up list of movements ("LISTA MOVIMENTI"), in the layout of Hype's: newest first, booking day then the day
   * of the operation, the description cut inside the words over a narrow column and going on into the next page, the
   * foot of the page in between, the totals at the end. Its 2020 rows are the ones of PAGE_1/PAGE_2 (one with another
   * booking day and text) plus one that statement does not have; 2019 makes the 100.00 that statement opens with.
   */
  public static final List<String> LIST_1 = List.of(
      "Piazza Esempio 1 - 10100 TORINO",
      "MARIO ESEMPIO",
      "Data 03/12/2026",
      "LISTA MOVIMENTI",
      "Ciao MARIO,",
      "questo e' il dettaglio dei movimenti che hai effettuato dal 15/11/2019 al 21/12/2020:",
      "DATA DATA DESCRIZIONE IMPORTO",
      "CONTABILE VALUTA OPERAZIONE",
      "13/02/2020 10/02/2020 ADDEBITO SDD ESEMP -87,50",
      "IO SPA",
      "20/01/2020 20/01/2020 Bonifico in uscita -5,00",
      "08/01/2020 05/01/2020 Bonifico in entrat +1.000,00",
      "a",
      "02/01/2020 02/01/2020 PAGAMENTO PRESS -12,50",
      "O - BAR ESEMPIO ",
      "TORINO",
      "20/12/2019 18/12/2019 PAGAMENTO PRESS -20,00",
      "O - MC DONALDapos",
      "Banca Sella S.p.A. - Piazza Esempio n. 1, 10100 Torino - Capitale sociale 1.000,00");
  public static final List<String> LIST_2 = List.of(
      ";S ESEMPIO",
      "15/11/2019 15/11/2019 RICARICA HYPE +120,00",
      "Totale Entrate: EUR 1.120,00",
      "Totale Uscite: EUR 125,00",
      "Banca Sella S.p.A. - Piazza Esempio n. 1, 10100 Torino - Capitale sociale 1.000,00");

  @Test
  void aListOfMovementsIsToldApartAndReadOldestFirst() {
    HypeStatement.Statement s = HypeStatement.parse(List.of(String.join("\n", LIST_1), String.join("\n", LIST_2)));
    assertEquals(HypeStatement.Format.MOVEMENTS, s.format());
    assertEquals(LocalDate.of(2019, 11, 15), s.from());
    assertEquals(LocalDate.of(2020, 12, 21), s.to());
    assertNull(s.opening());
    assertEquals(List.of("2019-11-15 120.00 RICARICA HYPE", "2019-12-18 -20.00 PAGAMENTO PRESSO - MC DONALD'S ESEMPIO",
            "2020-01-02 -12.50 PAGAMENTO PRESSO - BAR ESEMPIO TORINO", "2020-01-05 1000.00 Bonifico in entrata",
            "2020-01-20 -5.00 Bonifico in uscita", "2020-02-10 -87.50 ADDEBITO SDD ESEMPIO SPA"),
        s.movements().stream().map(m -> m.day() + " " + m.amount() + " " + m.description()).toList());
    // the booking day is kept as the other day of the row
    assertEquals(LocalDate.of(2020, 1, 8), s.movements().get(3).valueDay());
    assertTrue(s.adds(), "in 1,120.00 and out 125.00, as the totals say");
    List<RevolutMerge.Row> rows = HypeImport.rows(List.of(s));
    assertNull(rows.getFirst().balance(), "a list has no balances");
    assertEquals(LocalDate.of(2020, 1, 5).atTime(12, 0), rows.get(3).completed());
    assertEquals(LocalDate.of(2020, 1, 8).atTime(12, 0), rows.get(3).started());
    // the yearly statement is still read as one
    assertEquals(HypeStatement.Format.YEARLY,
        HypeStatement.parse(List.of(String.join("\n", PAGE_1), String.join("\n", PAGE_2))).format());
  }

  @Test
  void theFormatIsToldByTheMarkersOfTheFirstPage() {
    assertEquals(HypeStatement.Format.YEARLY, HypeStatement.detect(String.join("\n", PAGE_1)));
    assertEquals(HypeStatement.Format.MOVEMENTS, HypeStatement.detect(String.join("\n", LIST_1)));
    // the bank without the brand, or the brand without the bank: not a Hype PDF
    assertNull(HypeStatement.detect(String.join("\n", PAGE_1).replace("Hype - ", "")));
    assertNull(HypeStatement.detect(String.join("\n", LIST_1).replace("Banca Sella", "Banca Esempio")));
    assertNull(HypeStatement.detect("ESTRATTO CONTO\nSaldo contabile al 31/12/2019 100,00"));
  }

  @Test
  void aListWhoseTotalsDoNotMatchIsSaidSo() {
    List<String> wrong = LIST_2.stream().map(l -> l.replace("125,00", "126,00")).toList();
    assertFalse(HypeStatement.parse(List.of(String.join("\n", LIST_1), String.join("\n", wrong))).adds());
  }

  @Test
  void readFromAPdf() throws Exception {
    HypeStatement.Statement s = HypeStatement.read(pdf(List.of(PAGE_1, PAGE_2)));
    assertEquals(3, s.movements().size());
    assertTrue(s.adds());
    assertEquals("PAGAMENTO POS BAR ESEMPIO TORINO", s.movements().getFirst().description());
  }
}
