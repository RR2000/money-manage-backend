package com.rondinella.moneymanageapi.pension;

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
 * Made-up yearly statements of an open pension fund drawn as PDFs, every piece where the real layout puts it (the
 * column titles and the figures of the table of operations at their measured positions, amounts that do not fit their
 * cell over two lines around the date line). An invented fund, invented figures, nobody's name or member number.
 * {@code y} is from the top of the page.
 */
public final class PensionStatementFixtures {

  private record Piece(float x, float y, float size, String text) {
  }

  private static final class Page {
    final List<Piece> pieces = new ArrayList<>();

    Page text(float x, float y, float size, String text) {
      pieces.add(new Piece(x, y, size, text));
      return this;
    }
  }

  /** the columns of the table: where a wrapped figure starts, where a "0,00 euro" starts */
  private static final float[] WRAPPED = {213, 249, 287.8f, 321, 357, 395.4f, 433.6f, 471.4f};
  private static final float[] ZERO = {212, 248, 284.3f, 320, 356, 392, 429.8f, 473.2f};
  private static final float UNITS = 506.7f;

  /**
   * One operation: label lines, date, own and employer contributions, TFR, other, out, fees (as printed, e.g.
   * "(10,00)"), invested, unit value and units (null: zero).
   */
  public record Op(String[] label, String day, String employee, String employer, String tfr, String other,
                   String out, String fees, String invested, String nav, String units) {

    public static Op contribution(String day, String employee, String tfr, String fees, String invested, String nav,
                                  String units) {
      return new Op(new String[] {"contributo"}, day, employee, null, tfr, null, null, fees, invested, nav, units);
    }

    public static Op pending(String day, String tfr) {
      return new Op(new String[] {"movimenti", "non ancora", "investiti"}, day, null, null, tfr, null, null, null, null,
          null, null);
    }
  }

  /** the figures of a statement */
  public record Spec(int year, String startValue, String value, String units, String nav, String employeeTotal,
                     String employeeYear, String tfrTotal, String tfrYear, String resultTotal, String resultYear,
                     List<Op> ops, String totalEmployee, String totalTfr, String totalInvested) {
  }

  private PensionStatementFixtures() {
  }

  /** 2022: a first TFR with the yearly fee, two months, an own contribution, December pending */
  public static Spec spec2022() {
    return new Spec(2022, "50,00", "423,78", "41,144", "10,300", "35,00", "25,00", "350,00", "350,00", "17,78", "8,78",
        List.of(Op.contribution("28/02/2022", null, "150,00", "(10,00)", "140,00", "10,000", "14,000"),
            Op.contribution("31/03/2022", null, "100,00", null, "100,00", "10,100", "9,901"),
            Op.contribution("30/04/2022", null, "100,00", null, "100,00", "10,200", "9,804"),
            Op.contribution("30/06/2022", "25,00", null, null, "25,00", "10,250", "2,439"),
            Op.pending("31/12/2022", "120,00")),
        "25,00", "470,00", "365,00");
  }

  /** 2023: December 2022 invested in January, the fee in February, December pending */
  public static Spec spec2023() {
    return new Spec(2023, "423,78", "750,00", "75,000", "10,000", "35,00", "0,00", "660,00", "310,00", "45,22", "27,44",
        List.of(Op.contribution("31/01/2023", null, "120,00", null, "120,00", "10,000", "12,000"),
            Op.contribution("28/02/2023", null, "100,00", "(10,00)", "90,00", "10,000", "9,000"),
            Op.contribution("31/03/2023", null, "100,00", null, "100,00", "10,000", "10,000"),
            Op.pending("31/12/2023", "130,00")),
        null, "450,00", "310,00");
  }

  public static byte[] statement2022() throws Exception {
    return statement(spec2022());
  }

  public static byte[] statement2023() throws Exception {
    return statement(spec2023());
  }

  public static byte[] statement(Spec s) throws Exception {
    String start = "31/12/" + (s.year() - 1);
    String end = "31/12/" + s.year();
    Page p1 = new Page()
        .text(330, 60, 8, "Gentile Signore")
        .text(60, 110, 8, "FONDO PENSIONE APERTO")
        .text(60, 120, 8, "PREVIDENZA ESEMPIO")
        .text(60, 160, 8, "Prospetto fase di accumulo " + s.year())
        .text(60, 190, 8, "le inviamo il Prospetto delle prestazioni pensionistiche - fase di accumulo che le");
    Page p2 = new Page()
        .text(60, 80, 8, "FONDO PENSIONE APERTO")
        .text(60, 92, 8, "Soggetto istitutore: Esempio Assicurazioni S.p.A.")
        .text(60, 120, 8, "Prospetto delle prestazioni pensionistiche - fase di accumulo (Anno " + s.year() + ")")
        .text(60, 140, 8, "I tuoi dati (*)");
    Page p3 = new Page()
        .text(61.7f, 306, 9, "Come si e' formata la tua posizione individuale")
        .text(63.9f, 327.8f, 8, "Posizione individuale al " + start).text(396.5f, 327.8f, 8, s.startValue() + " euro")
        .text(63.9f, 349.4f, 8, "Sviluppo della posizione individuale").text(330.2f, 349.4f, 8, "Dall'iscrizione")
        .text(440.5f, 349.4f, 8, "Nel corso del " + s.year());
    String[][] lines = {
        {"contributi lavoratore", s.employeeTotal(), s.employeeYear()},
        {"contributi datore di lavoro", "0,00", "0,00"},
        {"TFR", s.tfrTotal(), s.tfrYear()},
        {"premi di risultato", "0,00", "0,00"},
        {"reintegri di anticipazioni", "0,00", "0,00"},
        {"trasferimenti da altra forma pensionistica", "0,00", "0,00"},
        {"anticipazioni", "0,00", "0,00"},
        {"riscatti parziali", "0,00", "0,00"},
        {"RITA", "0,00", "0,00"}};
    float y = 363.8f;
    for (String[] l : lines) {
      p3.text(113.6f, y, 6, "-").text(131.6f, y, 6, l[0]).text(342, y, 6, l[1] + " euro").text(460.7f, y, 6, l[2] + " euro");
      y += 7.8f;
    }
    p3.text(63.9f, 383.3f, 6, "Hai versato")
        .text(63.9f, 437.5f, 6, "Risultato netto della gestione").text(342, 437.5f, 6, s.resultTotal() + " euro")
        .text(460.7f, 437.5f, 6, s.resultYear() + " euro")
        .text(63.9f, 455.8f, 8, "Posizione individuale al " + end).text(391, 455.8f, 8, s.value() + " euro");

    Page p4 = new Page()
        .text(63.9f, 91.5f, 6, "(valori in euro)").text(192.1f, 91.5f, 6, "Posizione individuale a fine " + (s.year() - 1))
        .text(384.4f, 91.5f, 6, "Posizione individuale a fine " + s.year())
        .text(159.4f, 103.3f, 6, "Quota").text(208.7f, 103.3f, 6, "N.").text(249, 103.3f, 6, "Valore")
        .text(63.9f, 124.7f, 6, "LINEA ESEMPIO").text(160.6f, 124.7f, 6, "100,00").text(205.2f, 124.7f, 6, "5,000")
        .text(242.8f, 124.7f, 6, "10,000 euro").text(298.1f, 124.7f, 6, s.startValue() + " euro")
        .text(357.6f, 124.7f, 6, "100,00").text(400.3f, 124.7f, 6, s.units()).text(435, 124.7f, 6, s.nav() + " euro")
        .text(485.5f, 124.7f, 6, s.value() + " euro")
        .text(63.9f, 135.3f, 6, "TOTALE").text(165.4f, 135.3f, 6, "100").text(298.1f, 135.3f, 6, s.startValue() + " euro")
        .text(362.4f, 135.3f, 6, "100").text(485.5f, 135.3f, 6, s.value() + " euro")
        .text(74.5f, 259.7f, 8, "Dettaglio delle operazioni effettuate nell'anno")
        .text(63.1f, 280.7f, 6, "Tipologia di").text(108.5f, 280.7f, 6, "Data").text(148.2f, 280.7f, 6, "Comparto")
        .text(268.5f, 280.7f, 6, "Entrate").text(359.9f, 280.7f, 6, "Uscite").text(396.1f, 280.7f, 6, "Spese")
        .text(425.5f, 280.7f, 6, "Ammontare").text(475.6f, 280.7f, 6, "Val.").text(513.4f, 280.7f, 6, "N.")
        .text(63.1f, 288.1f, 6, "operazione").text(108.5f, 288.1f, 6, "operazione").text(395.8f, 288.1f, 6, "dirette")
        .text(429.3f, 288.1f, 6, "investito/").text(472.5f, 288.1f, 6, "quota").text(507.8f, 288.1f, 6, "quota")
        .text(216.1f, 290.8f, 6, "Contr.").text(252.1f, 290.8f, 6, "Contr.").text(291.4f, 290.8f, 6, "TFR")
        .text(326.1f, 290.8f, 6, "Altro")
        .text(404.8f, 295.6f, 6, "a").text(425.5f, 295.6f, 6, "disinvestito")
        .text(221.2f, 298.2f, 6, "lav").text(250.5f, 298.2f, 6, "dat.lav.").text(396.1f, 303.1f, 6, "carico");
    y = 316.9f;
    for (Op op : s.ops()) {
      String[] labels = op.label();
      if (labels.length == 1) {
        p4.text(63.1f, y, 6, labels[0]);
      } else {
        p4.text(63.1f, y - 7.5f, 6, labels[0]).text(63.1f, y, 6, labels[1]).text(63.1f, y + 7.5f, 6, labels[2]);
      }
      p4.text(109.9f, y, 6, op.day()).text(154.7f, y - 3.7f, 6, "LINEA ESEMPIO").text(161.9f, y + 3.8f, 6, "PRUDENTE");
      String[] figures = {op.employee(), op.employer(), op.tfr(), op.other(), op.out(), op.fees(), op.invested(),
          op.nav()};
      for (int i = 0; i < figures.length; i++) {
        figure(p4, i, y, figures[i], i == 7);
      }
      p4.text(op.units() == null ? 508.5f : UNITS, y, 6, op.units() == null ? "0,000" : op.units());
      y += 17.6f;
    }
    y += 4;
    p4.text(63.1f, y, 6, "TOTALE");
    String[] totals = {s.totalEmployee(), null, s.totalTfr(), null, null, null, s.totalInvested()};
    for (int i = 0; i < totals.length; i++) {
      if (i != 5) {
        figure(p4, i, y, totals[i], false);
      }
    }
    p4.text(71.3f, y + 20, 8, "AVVERTENZA: Verifica la correttezza delle informazioni riportate.")
        .text(63.9f, y + 60, 6, "Contributi versati e non dedotti").text(293.1f, y + 60, 6, "0,00 euro");
    return pdf(List.of(p1, p2, p3, p4));
  }

  /** a figure of column {@code i}: over two lines when not zero, else "0,00 euro" on the date line */
  private static void figure(Page p, int i, float y, String value, boolean nav) {
    if (value != null && !value.matches("[0,.]+")) {
      p.text(WRAPPED[i], y - 3.7f, 6, value).text(WRAPPED[i] + 3.4f, y + 3.8f, 6, "euro");
    } else if (nav) {
      p.text(ZERO[i], y - 3.7f, 6, "0,000").text(WRAPPED[i] + 3.4f, y + 3.8f, 6, "euro");
    } else {
      p.text(ZERO[i], y, 6, "0,00 euro");
    }
  }

  private static byte[] pdf(List<Page> pages) throws Exception {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      for (Page p : pages) {
        PDPage page = new PDPage(PDRectangle.A4);
        doc.addPage(page);
        float height = page.getMediaBox().getHeight();
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
          for (Piece piece : p.pieces) {
            cs.beginText();
            cs.setFont(font, piece.size());
            cs.newLineAtOffset(piece.x(), height - piece.y());
            cs.showText(piece.text());
            cs.endText();
          }
        }
      }
      doc.save(out);
      return out.toByteArray();
    }
  }
}
