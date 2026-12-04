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
 * A Hype PDF, in one of two formats, told apart by its text:
 * <ul>
 *   <li>{@link Format#YEARLY} statement: the movements ("dd/mm/yyyy dd/mm/yyyy amount description", the description
 *   going on over the next lines), the booked balance at the start and at the end ("Saldo contabile al dd/mm/yyyy
 *   amount").</li>
 *   <li>{@link Format#MOVEMENTS} list ("LISTA MOVIMENTI", e.g. from the opening to the closing of the account): newest
 *   first, "dd/mm/yyyy dd/mm/yyyy description +/-amount" (booking day, then the day of the operation), the description
 *   wrapped in a narrow column (cut inside the words, going on into the next page), no balances, the totals in and
 *   out at the end ("Totale Entrate: EUR x", "Totale Uscite: EUR y").</li>
 * </ul>
 * References with an account number in them and IBANs are taken out of the descriptions.
 */
public final class HypeStatement {

  public enum Format {
    YEARLY,
    MOVEMENTS
  }

  /**
   * a movement: day of the operation, the other day of the row (value day in a yearly statement, booking day in a
   * list), amount (+ in, - out), description
   */
  public record Movement(LocalDate day, LocalDate valueDay, BigDecimal amount, String description) {
  }

  /**
   * {@code from}/{@code opening}: the first booked balance; {@code to}/{@code closing}: the last one (a list: its
   * period, no balances); {@code totalIn}/{@code totalOut}: the totals a list states (null in a yearly statement)
   */
  public record Statement(Format format, LocalDate from, BigDecimal opening, LocalDate to, BigDecimal closing,
                          List<Movement> movements, BigDecimal totalIn, BigDecimal totalOut) {

    public Statement(LocalDate from, BigDecimal opening, LocalDate to, BigDecimal closing, List<Movement> movements) {
      this(Format.YEARLY, from, opening, to, closing, movements, null, null);
    }

    /** a yearly statement: the movements added to the opening give the closing; a list: its totals in and out */
    public boolean adds() {
      if (format == Format.MOVEMENTS) {
        return totalIn != null && totalOut != null && in().compareTo(totalIn) == 0 && out().compareTo(totalOut) == 0;
      }
      return opening != null && closing != null
          && opening.add(sum()).compareTo(closing) == 0;
    }

    public BigDecimal in() {
      return movements.stream().map(Movement::amount).filter(a -> a.signum() > 0).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal out() {
      return movements.stream().map(Movement::amount).filter(a -> a.signum() < 0).reduce(BigDecimal.ZERO, BigDecimal::add)
          .negate();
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

  /** the format of the text of the pages: a list says so on its first page */
  public static Format format(List<String> pages) {
    return !pages.isEmpty() && LIST_TITLE.matcher(pages.getFirst()).find() ? Format.MOVEMENTS : Format.YEARLY;
  }

  /** the bank behind Hype: on the first page of both formats */
  public static final String BANK = "Banca Sella";
  /** the brand: on the first page of a yearly statement (any case), not of a list */
  public static final String BRAND = "hype";

  /**
   * Whether the text of a first page is a Hype PDF, and in which format: a list has its title ({@link #format}) and
   * {@link #BANK}; a yearly statement has {@link #BANK} and {@link #BRAND}. Null: not a Hype PDF. Reading does not
   * depend on it: {@link #parse} takes any text.
   */
  public static Format detect(String firstPage) {
    if (firstPage == null || !firstPage.contains(BANK)) {
      return null;
    }
    if (format(List.of(firstPage)) == Format.MOVEMENTS) {
      return Format.MOVEMENTS;
    }
    return firstPage.toLowerCase(java.util.Locale.ROOT).contains(BRAND) ? Format.YEARLY : null;
  }

  /** the statement from the text of its pages, in its format */
  public static Statement parse(List<String> pages) {
    return format(pages) == Format.MOVEMENTS ? parseList(pages) : parseYearly(pages);
  }

  private static final Pattern LIST_TITLE = Pattern.compile("(?m)^\\s*LISTA MOVIMENTI\\s*$");
  private static final Pattern LIST_PERIOD = Pattern.compile("dal (\\d{2}/\\d{2}/\\d{4}) al (\\d{2}/\\d{2}/\\d{4})");
  private static final Pattern LIST_ROW = Pattern.compile(
      "^(\\d{2}/\\d{2}/\\d{4}) (\\d{2}/\\d{2}/\\d{4}) (.*?) ?([+-][\\d.]+,\\d{2})$");
  private static final Pattern LIST_TOTAL = Pattern.compile("^Totale (Entrate|Uscite):\\D*([\\d.]+,\\d{2})");
  /** the foot of a page of a list: it does not end a description, which goes on into the next page */
  private static final Pattern LIST_FOOT = Pattern.compile(
      "^(Banca Sella|Hype S\\.p\\.A|Laghi Alto|Nazionale di Garanzia|Pagina \\d)");

  /** a list: newest first in the file, oldest first here (the order of the file within a day reversed too) */
  static Statement parseList(List<String> pages) {
    List<Movement> movements = new ArrayList<>();
    LocalDate from = null;
    LocalDate to = null;
    BigDecimal totalIn = null;
    BigDecimal totalOut = null;
    String[] cur = null;
    for (String page : pages) {
      for (String raw : page.split("\\R")) {
        // the end of a line is kept: a description cut at a space has it there
        String line = raw.stripLeading();
        Matcher p = LIST_PERIOD.matcher(line);
        if (from == null && p.find()) {
          from = LocalDate.parse(p.group(1), DAY);
          to = LocalDate.parse(p.group(2), DAY);
        }
        Matcher t = LIST_TOTAL.matcher(line);
        if (t.find()) {
          if (cur != null) {
            movements.add(listMovement(cur));
            cur = null;
          }
          if (t.group(1).equals("Entrate")) {
            totalIn = amount(t.group(2));
          } else {
            totalOut = amount(t.group(2));
          }
          continue;
        }
        Matcher m = LIST_ROW.matcher(line.stripTrailing());
        if (m.matches()) {
          if (cur != null) {
            movements.add(listMovement(cur));
          }
          cur = new String[] {m.group(1), m.group(2), m.group(4), m.group(3) + " "};
        } else if (cur != null && !line.isBlank() && !LIST_FOOT.matcher(line).find()) {
          // the column cuts inside the words: the next line goes on where this one stopped
          cur[3] = cur[3].substring(0, cur[3].length() - 1) + line + " ";
        }
      }
    }
    if (cur != null) {
      movements.add(listMovement(cur));
    }
    java.util.Collections.reverse(movements);
    return new Statement(Format.MOVEMENTS, from, null, to, null, List.copyOf(movements), totalIn, totalOut);
  }

  private static Movement listMovement(String[] row) {
    String text = row[3].replace("&apos;", "'").replace("apos;", "'").replace("&amp;", "&");
    return new Movement(LocalDate.parse(row[1], DAY), LocalDate.parse(row[0], DAY), amount(row[2].replace("+", "")),
        clean(text));
  }

  /** a yearly statement; a description never goes on into the next page */
  static Statement parseYearly(List<String> pages) {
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
