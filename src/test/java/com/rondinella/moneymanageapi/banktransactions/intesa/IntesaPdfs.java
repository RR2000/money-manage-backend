package com.rondinella.moneymanageapi.banktransactions.intesa;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Made-up Intesa Sanpaolo statements, drawn with the layout of the real ones (positions, labels, columns), in the three
 * ways the bank has printed them: plain text; amounts as 1-bit images in the small amount font
 * ({@code intesa/amount-glyphs.txt}), the titles of the sections not as text; a font whose characters extract as
 * private-use codes (its ToUnicode map replaced). No real data.
 */
public final class IntesaPdfs {

  public enum Style { TEXT, IMAGES, PRIVATE }

  /**
   * A movement: day, description lines, amount (+ in, - out); {@code shapeless}: in the image style its amount is drawn
   * in a shape the amount font does not have.
   */
  public record Mov(LocalDate day, List<String> lines, BigDecimal amount, boolean shapeless) {
  }

  /**
   * A section: opening, movements, the bank's totals (null: the sums of the movements), closing (null: the right one;
   * not drawn in the image style of the Salvadanaio, as in the real statements).
   */
  public record Sec(BigDecimal opening, List<Mov> movements, BigDecimal bankDebits, BigDecimal bankCredits,
                    BigDecimal closing) {

    public static Sec of(String opening, Mov... movements) {
      return new Sec(new BigDecimal(opening), List.of(movements), null, null, null);
    }

    BigDecimal debits() {
      return bankDebits != null ? bankDebits : movements.stream().map(Mov::amount).filter(a -> a.signum() < 0)
          .map(BigDecimal::negate).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    BigDecimal credits() {
      return bankCredits != null ? bankCredits : movements.stream().map(Mov::amount).filter(a -> a.signum() > 0)
          .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    BigDecimal closingValue() {
      return closing != null ? closing : opening.add(movements.stream().map(Mov::amount)
          .reduce(BigDecimal.ZERO, BigDecimal::add));
    }
  }

  public static Mov mov(String day, String amount, String... lines) {
    return new Mov(LocalDate.parse(day), List.of(lines), new BigDecimal(amount), false);
  }

  public static Mov shapeless(String day, String amount, String... lines) {
    return new Mov(LocalDate.parse(day), List.of(lines), new BigDecimal(amount), true);
  }

  private static final float H = 842.4f;
  private static final float SIZE = 7.9f;
  private static final float DEBIT_RIGHT = 432;
  private static final float CREDIT_RIGHT = 531;
  private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
  /** a shape the amount font does not have (a long dash), drawn before a shapeless amount: never guessed */
  private static final char DASH = '~';
  private static final String DASH_KEY = "3x12@10:111111111111111111111111111111111111";

  private IntesaPdfs() {
  }

  /** a statement of the quarter that starts the day after {@code openingDay} */
  public static byte[] statement(Style style, LocalDate openingDay, Sec account, Sec salvadanaio) throws IOException {
    LocalDate closingDay = openingDay.plusDays(1).plusMonths(3).minusDays(1);
    try (PDDocument doc = new PDDocument()) {
      PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      PDPage page = new PDPage(new PDRectangle(612, H));
      doc.addPage(page);
      try (PDPageContentStream c = new PDPageContentStream(doc, page)) {
        Pen pen = new Pen(doc, c, font, style);
        float y = 113;
        y = section(pen, y, "Dettaglio movimenti del conto corrente.", account, openingDay, closingDay, true);
        if (salvadanaio != null) {
          section(pen, y + 30, "Dettaglio movimenti del XME Salvadanaio.", salvadanaio, openingDay, closingDay,
              style != Style.IMAGES);
        }
      }
      if (style == Style.PRIVATE) {
        privateCodes(doc, font);
      }
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      doc.save(out);
      return out.toByteArray();
    }
  }

  private static float section(Pen pen, float y, String title, Sec sec, LocalDate openingDay, LocalDate closingDay,
                               boolean closing) throws IOException {
    if (pen.style != Style.IMAGES) {
      pen.text(8, y, title, 10);
    }
    y += 30;
    pen.text(23, y, "Saldo iniziale al " + DMY.format(openingDay), SIZE);
    pen.amount(CREDIT_RIGHT, y, sec.opening());
    y += 14;
    pen.text(23, y, "Data Operazione", SIZE);
    pen.text(94, y, "Data Valuta", SIZE);
    pen.text(162, y, "Descrizione", SIZE);
    pen.text(385, y, "Addebiti", SIZE);
    pen.text(487, y, "Accrediti", SIZE);
    for (Mov m : sec.movements()) {
      y += 12;
      pen.text(23, y, DMY.format(m.day()), SIZE);
      pen.text(94, y, DMY.format(m.day()), SIZE);
      for (int i = 0; i < m.lines().size(); i++) {
        pen.text(162, y + i * 10, m.lines().get(i), SIZE);
      }
      pen.amount(m.amount().signum() < 0 ? DEBIT_RIGHT : CREDIT_RIGHT, y, m.amount().abs(), m.shapeless());
      y += Math.max(0, m.lines().size() - 1) * 10;
    }
    y += 16;
    pen.text(162, y, "Totali", SIZE);
    pen.amount(DEBIT_RIGHT, y, sec.debits());
    pen.text(DEBIT_RIGHT + 2, y, "€", SIZE);
    pen.amount(CREDIT_RIGHT, y, sec.credits());
    pen.text(CREDIT_RIGHT + 2, y, "€", SIZE);
    y += 14;
    if (closing) {
      pen.text(23, y, "Saldo finale al " + DMY.format(closingDay), SIZE);
      if (pen.style == Style.IMAGES) {
        // as in the statement of the last quarter of a year: the balance at the end of the year, in its own box
        pen.amount(305, y, sec.closingValue());
      } else {
        pen.amount(CREDIT_RIGHT, y, sec.closingValue());
      }
    }
    return y;
  }

  /** draws text and amounts; y is the baseline, from the top */
  private static final class Pen {
    final PDDocument doc;
    final PDPageContentStream c;
    final PDType1Font font;
    final Style style;

    Pen(PDDocument doc, PDPageContentStream c, PDType1Font font, Style style) {
      this.doc = doc;
      this.c = c;
      this.font = font;
      this.style = style;
    }

    void text(float x, float y, String text, float size) throws IOException {
      c.beginText();
      c.setFont(font, size);
      c.newLineAtOffset(x, H - y);
      c.showText(text);
      c.endText();
    }

    void amount(float right, float y, BigDecimal value) throws IOException {
      amount(right, y, value, false);
    }

    void amount(float right, float y, BigDecimal value, boolean shapeless) throws IOException {
      String text = (shapeless ? String.valueOf(DASH) : "") + format(value);
      if (style == Style.IMAGES) {
        image(right, y, text);
        return;
      }
      float w = font.getStringWidth(text) / 1000 * SIZE;
      text(right - w, y, text, SIZE);
    }

    /** the amount as the bank draws it: a 324 x 27 image, 78 x 6.7 points, the text right aligned in it */
    void image(float right, float y, String text) throws IOException {
      PDImageXObject img = LosslessFactory.createFromImage(doc, bitmap(text));
      float w = 78;
      float h = 6.7f;
      float middle = y - SIZE * 0.33f;
      c.drawImage(img, right - w, H - (middle + h / 2), w, h);
    }
  }

  public static String format(BigDecimal value) {
    DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ITALY));
    return f.format(value);
  }

  /** an amount in the shapes of the amount font, right aligned, 2 columns between characters */
  static BufferedImage bitmap(String text) {
    int width = 324;
    int height = 27;
    BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        img.setRGB(x, y, 0xFFFFFF);
      }
    }
    Map<Character, String> keys = new HashMap<>();
    IntesaGlyphs.shapes().forEach((k, ch) -> keys.put(ch, k));
    int right = width - 2;
    for (int i = text.length() - 1; i >= 0; i--) {
      String key = text.charAt(i) == DASH ? DASH_KEY : keys.get(text.charAt(i));
      int rows = Integer.parseInt(key.substring(0, key.indexOf('x')));
      int cols = Integer.parseInt(key.substring(key.indexOf('x') + 1, key.indexOf('@')));
      int top = Integer.parseInt(key.substring(key.indexOf('@') + 1, key.indexOf(':')));
      String bits = key.substring(key.indexOf(':') + 1);
      int left = right - cols;
      for (int r = 0; r < rows; r++) {
        for (int k = 0; k < cols; k++) {
          if (bits.charAt(r * cols + k) == '1') {
            img.setRGB(left + k, top + r, 0x000000);
          }
        }
      }
      right = left - 2;
    }
    return img;
  }

  /**
   * The font's characters extract as private-use codes, as in the statement of 2025Q2: digits from U+E0BE, the
   * punctuation of the bank's font, the letters (and the euro sign) on codes of their own.
   */
  private static void privateCodes(PDDocument doc, PDType1Font font) throws IOException {
    StringBuilder chars = new StringBuilder();
    int n = 0;
    for (int code = 0x20; code <= 0xFF; code++) {
      int target;
      if (code >= '0' && code <= '9') {
        target = 0xE0BE + code - '0';
      } else if (code == ' ') {
        target = 0xE094;
      } else if (code == '.') {
        target = 0xE03E;
      } else if (code == ',') {
        target = 0xE096;
      } else if (code == '+') {
        target = 0xE041;
      } else if (code == ':') {
        target = 0xE065;
      } else {
        // the others scattered: the letters are not in alphabetical order
        target = 0xE100 + (code * 37) % 256;
      }
      chars.append(String.format("<%02X> <%04X>%n", code, target));
      n++;
    }
    String cmap = "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
        + "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
        + "/CMapName /Private-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<00> <FF>\nendcodespacerange\n"
        + n + " beginbfchar\n" + chars + "endbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n";
    PDStream stream = new PDStream(doc);
    try (OutputStream out = stream.createOutputStream()) {
      out.write(cmap.getBytes(StandardCharsets.US_ASCII));
    }
    font.getCOSObject().setItem(COSName.TO_UNICODE, stream);
  }
}
