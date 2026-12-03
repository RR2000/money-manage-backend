package com.rondinella.moneymanageapi.banktransactions.hype;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The yearly statement of Hype (PDF, plain text): the movements ("dd/mm/yyyy dd/mm/yyyy amount description", the
 * description going on over the next lines), the booked balance at the start and at the end ("Saldo contabile al
 * dd/mm/yyyy amount"). References with an account number in them and IBANs are taken out of the descriptions.
 */
public final class HypeStatement {

  /** a movement: day of the operation, value day, amount (+ in, - out), description */
  public record Movement(LocalDate day, LocalDate valueDay, BigDecimal amount, String description) {
  }

  /** {@code from}/{@code opening}: the first booked balance; {@code to}/{@code closing}: the last one */
  public record Statement(LocalDate from, BigDecimal opening, LocalDate to, BigDecimal closing,
                          List<Movement> movements) {

    /** the movements added to the opening give the closing */
    public boolean adds() {
      return opening != null && closing != null
          && opening.add(sum()).compareTo(closing) == 0;
    }

    public BigDecimal sum() {
      return movements.stream().map(Movement::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
  }

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu");
  private static final Pattern ROW = Pattern.compile("^(\\d{2}/\\d{2}/\\d{4}) (\\d{2}/\\d{2}/\\d{4}) (-?[\\d.]+,\\d{2}) (.*)$");
  private static final Pattern BALANCE = Pattern.compile("[Ss]aldo contabile al (\\d{2}/\\d{2}/\\d{4}) (-?[\\d.]+,\\d{2})");
  /** the lines that end a description: the heads and feet of the pages, the summaries */
  private static final Pattern STOP = Pattern.compile("^(Pagina \\d|Data$|Operazione$|Data Valuta|Addebito|Cambio$|Saldo"
      + "|ESTRATTO|Conto n|IBAN|Iban|Numero REA|Numero Conto|Totale|GIACENZA|Giacenza|INFORMAZIONI|Stato Conto|Conto Plus"
      + "|Biella|Hype S\\.p\\.A|Capitale sociale)");
  private static final Pattern IBAN = Pattern.compile("\\b[A-Z]{2}\\s?\\d{2}\\s?[A-Z][\\dA-Z\\s]{10,30}\\d\\b");
  private static final Pattern REFERENCE = Pattern.compile("\\b[0-9A-Z]*\\d{10,}[0-9A-Z]*\\b");
  private static final Pattern LETTERS = Pattern.compile("^[A-Z]*");

  private HypeStatement() {
  }

  public static Statement read(byte[] pdf) throws IOException {
    try (PDDocument doc = Loader.loadPDF(pdf)) {
      List<String> pages = new ArrayList<>();
      PDFTextStripper stripper = new PDFTextStripper();
      stripper.setSortByPosition(true);
      for (int p = 1; p <= doc.getNumberOfPages(); p++) {
        stripper.setStartPage(p);
        stripper.setEndPage(p);
        pages.add(stripper.getText(doc));
      }
      return parse(pages);
    }
  }

  /** the statement from the text of its pages; a description never goes on into the next page */
  public static Statement parse(List<String> pages) {
    List<Movement> movements = new ArrayList<>();
    LocalDate from = null;
    LocalDate to = null;
    BigDecimal opening = null;
    BigDecimal closing = null;
    for (String page : pages) {
      String[] cur = null;
      for (String raw : page.split("\\R")) {
        String line = raw.strip();
        Matcher b = BALANCE.matcher(line);
        if (b.find()) {
          LocalDate day = LocalDate.parse(b.group(1), DAY);
          BigDecimal amount = amount(b.group(2));
          if (from == null || day.isBefore(from)) {
            from = day;
            opening = amount;
          }
          if (to == null || day.isAfter(to)) {
            to = day;
            closing = amount;
          }
        }
        Matcher m = ROW.matcher(line);
        if (m.matches()) {
          if (cur != null) {
            movements.add(movement(cur));
          }
          cur = new String[] {m.group(1), m.group(2), m.group(3), m.group(4)};
        } else if (cur != null && !line.isEmpty()) {
          if (STOP.matcher(line).find()) {
            movements.add(movement(cur));
            cur = null;
          } else {
            cur[3] = cur[3] + " " + line;
          }
        }
      }
      if (cur != null) {
        movements.add(movement(cur));
      }
    }
    if (to != null && from != null && to.equals(from)) {
      // one balance only: no closing
      to = null;
      closing = null;
    }
    return new Statement(from, opening, to, closing, List.copyOf(movements));
  }

  private static Movement movement(String[] row) {
    return new Movement(LocalDate.parse(row[0], DAY), LocalDate.parse(row[1], DAY), amount(row[2]), clean(row[3]));
  }

  /** an IBAN out; a reference with ten digits or more kept only as its letters (e.g. a bank's code) */
  static String clean(String description) {
    String text = IBAN.matcher(description.replaceAll("\\s+", " ")).replaceAll("");
    Matcher m = REFERENCE.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      Matcher letters = LETTERS.matcher(m.group());
      m.appendReplacement(out, Matcher.quoteReplacement(letters.find() ? letters.group() : ""));
    }
    m.appendTail(out);
    return out.toString().replaceAll("\\s+", " ").replace(" - - ", " - ").strip();
  }

  private static BigDecimal amount(String text) {
    return new BigDecimal(text.replace(".", "").replace(',', '.'));
  }
}
