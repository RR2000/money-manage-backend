package com.rondinella.moneymanageapi.salary;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Made-up payslips and certificates drawn as PDFs, every piece where the real layout puts it: an employer, amounts and
 * periods invented, nobody's name or fiscal code. {@code y} is from the top of the page.
 */
public final class PayslipFixtures {

  private static final float SIZE = 7;

  private record Piece(float x, float y, String text, boolean right) {
  }

  /** the pieces of one page */
  public static final class Page {
    private final List<Piece> pieces = new ArrayList<>();

    public Page text(float x, float y, String text) {
      pieces.add(new Piece(x, y, text, false));
      return this;
    }

    /** a piece whose right edge is at {@code x} */
    public Page right(float x, float y, String text) {
      pieces.add(new Piece(x, y, text, true));
      return this;
    }
  }

  private PayslipFixtures() {
  }

  public static byte[] pdf(List<Page> pages) throws Exception {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      for (Page p : pages) {
        PDPage page = new PDPage(PDRectangle.A4);
        doc.addPage(page);
        float height = page.getMediaBox().getHeight();
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
          for (Piece piece : p.pieces) {
            float x = piece.right() ? piece.x() - font.getStringWidth(piece.text()) / 1000 * SIZE : piece.x();
            cs.beginText();
            cs.setFont(font, SIZE);
            cs.newLineAtOffset(x, height - piece.y());
            cs.showText(piece.text());
            cs.endText();
          }
        }
      }
      doc.save(out);
      return out.toByteArray();
    }
  }

  /** a line of pay: code, description, then quantity, unit, figurative, deduction, earning (null: empty) */
  static void pay(Page p, float y, String code, String description, String quantity, String unit, String figurative,
                  String deduction, String earning) {
    p.text(21, y, code).text(58, y, description);
    amounts(p, y, quantity, unit, figurative, deduction, earning);
  }

  static void amounts(Page p, float y, String c273, String c344, String c424, String c500, String c568) {
    if (c273 != null) {
      p.right(273, y, c273);
    }
    if (c344 != null) {
      p.right(344, y, c344);
    }
    if (c424 != null) {
      p.right(424, y, c424);
    }
    if (c500 != null) {
      p.right(500, y, c500);
    }
    if (c568 != null) {
      p.right(568, y, c568);
    }
  }

  /** the head of a payslip: the employer and the period (e.g. "Marzo", "2026", or "Dicembre,", "2025,", "Tredicesima") */
  static Page head(String... period) {
    Page p = new Page();
    p.text(21, 84, "LIBRO UNICO DEL LAVORO").text(189, 84, "Sede INAIL");
    p.text(22, 98, "ESEMPIO SERVIZI S.R.L");
    p.text(279, 127, "Data Nascita").text(351, 127, "Codice Fiscale");
    p.text(385, 262, "Periodo Competenza");
    p.text(118, 277, "TOTALE").right(260, 277, "2.000,00");
    float x = 339;
    for (String part : period) {
      p.text(x, 277, part);
      x += 45;
    }
    p.text(21, 295, "Variabili 01/2026");
    p.text(58, 315, "VOCI RETRIBUTIVE").text(237, 315, "ORE/GIORNI").text(285, 315, "IMPORTO UNITARIO")
        .text(460, 315, "TRATTENUTE").text(526, 315, "COMPETENZE");
    return p;
  }

  static void social(Page p, float y) {
    p.text(58, y, "TRATTENUTE PREVIDENZIALI").text(311, y, "IMPONIBILI").text(393, y, "ALIQUOTE")
        .text(460, y, "TRATTENUTE").text(526, y, "COMPETENZE");
  }

  static void local(Page p, float y) {
    p.text(58, y, "ADDIZIONALI").text(255, y, "ANNO").text(305, y, "IMPON/RATA").text(388, y, "FIGURATIVE")
        .text(460, y, "TRATTENUTE");
  }

  /**
   * The figures under the lines: taxable income, totals, pay day, net, TFR of the year to the fund, income tax of the
   * month, and the year-end adjustment (credit, debit; null: none).
   */
  static void foot(Page p, String taxable, String deductions, String gross, String payDay, String net,
                   String tfrFundYear, String tax, String credit, String debit) {
    p.text(77, 591, "Descrizione Imponibile Fiscale").text(264, 591, "Imponibili").text(372, 591, "Lordo")
        .text(440, 591, "Totale Trattenute").text(506, 591, "Totale Competenze");
    p.text(23, 596, "Emolumenti correnti").right(326, 596, taxable);
    p.right(500, 621, deductions).right(570, 621, gross);
    p.text(27, 639, "IBAN").text(234, 639, "Data valuta: " + payDay);
    p.text(484, 645, "NETTO");
    p.text(26, 658, "Acc.TFR 12/25 AP").text(167, 658, "Accant. TFR AC").text(233, 658, "TFR F. Compl. AC");
    p.right(224, 669, tfrFundYear).right(292, 669, tfrFundYear).right(533, 671, net);
    p.text(30, 688, "Imposta Lorda").text(442, 688, "Totale Detrazioni").text(515, 688, "Imposta Netta");
    p.right(569, 696, tax);
    p.text(29, 711, "Retr. Utile TFR").text(215, 711, "Imponibile Fiscale Annuo");
    p.right(267, 718, "20.000,00");
    p.text(26, 730, "Imp. INPS Progr.").text(89, 730, "Ctr. INPS Progr.").text(212, 730, "Cong. Credito Cong. Debito");
    p.right(78, 739, "20.000,00").right(142, 739, "1.838,00");
    if (credit != null) {
      p.right(254, 739, credit);
    }
    if (debit != null) {
      p.right(303, 739, debit);
    }
    p.text(144, 753, "Maturate").text(31, 761, "FERIE").right(161, 761, "12,00");
  }

  /**
   * March 2026: pay 2.000 + overtime 30 + a one-off 100 = gross 2.130; INPS 195,75 less an exemption of 100; regional
   * 30 and municipal 8 (installments of 2025); income tax 300: deductions 433,75, net 1.696,25; TFR 150 to the fund.
   */
  public static byte[] march() throws Exception {
    Page p = head("Marzo", "2026");
    pay(p, 324, "AA001", "Retribuzione", "21,00", "95,23810", null, null, "2.000,00");
    pay(p, 334, "S00125", "Straordinario 125%", "2,00", "15,00000", null, null, "30,00");
    pay(p, 344, "I0001", "Una Tantum (One Time Lump Sum)", null, null, null, null, "100,00");
    pay(p, 354, "TN0001", "Buono Pasto Esente*", "20,00", "8,00000", "160,00", null, null);
    pay(p, 364, "W00001", "TFR a FONDO ESEMPIO", null, "150,00000", "150,00", null, null);
    social(p, 393);
    p.text(21, 403, "100").text(58, 403, "INPS-FPLD/IVS").text(196, 403, "c/DIP");
    amounts(p, 403, null, "2.130,00", "9,190", "195,75", null);
    p.text(21, 412, "D01").text(58, 412, "Esonero dip. L.213/23-mese").text(196, 412, "c/DIP");
    amounts(p, 412, null, "2.130,00", "4,695", null, "100,00");
    local(p, 442);
    p.text(21, 452, "401").text(58, 452, "Addizionale regionale");
    amounts(p, 452, "2025", "300,00", "30,00", "30,00", null);
    p.text(58, 461, "REGIONE ESEMPIO");
    p.text(21, 471, "402").text(58, 471, "Addizionale comunale");
    amounts(p, 471, "2025", "80,00", "8,00", "8,00", null);
    foot(p, "1.934,25", "433,75", "2.130,00", "27-03-2026", "1.696,25", "450,00", "300,00", null, null);
    return pdf(List.of(p));
  }

  /**
   * December 2025: pay 2.000, INPS 183,80, income tax 250 with a year-end debit of 20: deductions 453,80, net
   * 1.546,20, paid on 18-12-2025 with the thirteenth month; the local taxes of 2025 due in all: regional 280, municipal
   * balance 70.
   */
  public static byte[] december() throws Exception {
    Page p = head("Dicembre,", "2025");
    pay(p, 324, "AA001", "Retribuzione", "21,00", "95,23810", null, null, "2.000,00");
    pay(p, 334, "W00001", "TFR a FONDO ESEMPIO", null, "140,00000", "140,00", null, null);
    social(p, 393);
    p.text(21, 403, "100").text(58, 403, "INPS-FPLD/IVS").text(196, 403, "c/DIP");
    amounts(p, 403, null, "2.000,00", "9,190", "183,80", null);
    local(p, 442);
    p.text(21, 452, "401").text(58, 452, "Addizionale regionale");
    amounts(p, 452, "2025", "26.000,00", "280,00", null, null);
    p.text(21, 471, "402").text(58, 471, "Addizionale comunale");
    amounts(p, 471, "2025", "26.000,00", "70,00", null, null);
    foot(p, "1.816,20", "453,80", "2.000,00", "18-12-2025", "1.546,20", "1.680,00", "250,00", null, "20,00");
    return pdf(List.of(p));
  }

  /** the thirteenth month of 2025: 2.000, INPS 183,80, income tax 316,20: net 1.500, paid on 18-12-2025 */
  public static byte[] thirteenth() throws Exception {
    Page p = head("Dicembre,", "2025,", "Tredicesima");
    pay(p, 324, "R0001", "Tredicesima", "1,00", "2.000,00000", null, null, "2.000,00");
    pay(p, 334, "W00001", "TFR a FONDO ESEMPIO", null, "140,00000", "140,00", null, null);
    social(p, 393);
    p.text(21, 403, "100").text(58, 403, "INPS-FPLD/IVS").text(196, 403, "c/DIP");
    amounts(p, 403, null, "2.000,00", "9,190", "183,80", null);
    foot(p, "1.816,20", "500,00", "2.000,00", "18-12-2025", "1.500,00", "1.540,00", "316,20", null, null);
    return pdf(List.of(p));
  }

  /** a payslip whose total pay is not what its lines add up to */
  public static byte[] notAddingUp() throws Exception {
    Page p = head("Aprile", "2026");
    pay(p, 324, "AA001", "Retribuzione", "21,00", "95,23810", null, null, "2.000,00");
    social(p, 393);
    p.text(21, 403, "100").text(58, 403, "INPS-FPLD/IVS").text(196, 403, "c/DIP");
    amounts(p, 403, null, "2.000,00", "9,190", "183,80", null);
    foot(p, "1.816,20", "433,80", "2.100,00", "27-04-2026", "1.666,20", "600,00", "250,00", null, null);
    return pdf(List.of(p));
  }

  /**
   * The certificate of 2025: income 26.000, income tax 3.000, regional 280, municipal advance 25 and balance 70, next
   * advance 24; social taxable 26.500, the employee's contributions 2.450.
   */
  public static byte[] certificate2025() throws Exception {
    Page first = new Page().text(237, 86, "CERTIFICAZIONE DI CUI ALL'ART. 4, COMMI 6-ter e 6-quater,")
        .text(237, 98, "D E L").text(284, 98, "D .P .R .").text(362, 98, "R E L A TI V A")
        .text(424, 98, "A LL 'A N N O").text(483, 98, "2025");
    Page fiscal = new Page().text(130, 76, "CERTIFICAZIONE LAVORO DIPENDENTE, ASSIMILATI ED ASSISTENZA FISCALE")
        .text(37, 97, "DATI FISCALI")
        .text(115, 118, "1").text(225, 118, "2").text(333, 118, "3").text(442, 118, "4")
        .right(217, 121, "26.000,00")
        .text(115, 231, "21").text(204, 231, "22").text(293, 231, "26").text(381, 231, "27").text(470, 231, "29")
        .right(197, 234, "3.000,00").right(284, 234, "280,00").right(371, 234, "25,00").right(459, 234, "70,00")
        .right(546, 234, "24,00");
    Page social = new Page().text(37, 75, "DATI PREVIDENZIALI")
        .text(305, 89, "Imponibile previdenziale")
        .text(115, 95, "1").text(225, 95, "2").text(259, 95, "3").text(293, 95, "4").text(381, 95, "5")
        .text(477, 95, "6")
        .text(134, 98, "1234567890").text(234, 98, "X").right(375, 98, "26.500,00").right(550, 98, "2.450,00");
    return pdf(List.of(first, fiscal, social));
  }
}
