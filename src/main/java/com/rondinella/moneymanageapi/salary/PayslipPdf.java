package com.rondinella.moneymanageapi.salary;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An Italian payslip of the "Libro Unico del Lavoro" layout (as many payroll services print it), read by the
 * position of its pieces of text: the lines of pay, social contributions, local and income taxes with their columns,
 * then the totals, the net pay, the TFR and the tax of the month. Who the employee is (name, fiscal code, address,
 * IBAN) is never read.
 */
public final class PayslipPdf {

  /** where a line is: pay, social contributions (INPS), regional and municipal taxes, income tax corrections */
  public enum Section { PAY, SOCIAL, LOCAL_TAX, INCOME_TAX }

  /** what a line of pay is, from its description */
  public enum Category { BASE, OVERTIME, THIRTEENTH, BONUS, TFR, BENEFIT, OTHER }

  /**
   * A line: its code and description, then the amounts by column (null: empty). {@code base} is the unit amount of a
   * line of pay or the taxable amount of a contribution or tax; {@code rate} the rate of a contribution; {@code
   * figurative} an amount that is not paid (TFR, benefits); {@code deduction} and {@code earning} what it takes or
   * gives.
   */
  public record Line(Section section, String code, String description, Category category, BigDecimal quantity,
                     BigDecimal base, BigDecimal rate, BigDecimal figurative, BigDecimal deduction,
                     BigDecimal earning) {
  }

  /**
   * A payslip: the month (a thirteenth month pay is a payslip of its own), the day it is paid, the totals as printed
   * (gross pay, deductions, net pay), the taxable income of the month and the income tax withheld (the tax of the month
   * with the year-end adjustment, as the yearly certificate counts it), the TFR paid to a pension fund in the year so
   * far, the lines, and the checks that did not add up (none: the lines make the totals).
   */
  public record Slip(String employer, int year, int month, boolean thirteenth, LocalDate payDay,
                     BigDecimal gross, BigDecimal deductions, BigDecimal net, BigDecimal taxable,
                     BigDecimal incomeTax, BigDecimal tfrFundYear, List<Line> lines, List<String> problems) {

    /** the employee's social contributions: what the lines take, less what an exemption gives back */
    public BigDecimal social() {
      BigDecimal out = BigDecimal.ZERO;
      for (Line l : lines) {
        if (l.section() == Section.SOCIAL) {
          out = l.deduction() == null ? out : out.add(l.deduction());
          out = l.earning() == null ? out : out.subtract(l.earning());
        }
      }
      return out;
    }

    /**
     * What a local tax line says is due for {@code year} in all ({@code kind} "regionale" or "comunale"), on the
     * December payslip: the figure the yearly certificate gives; null: no such line.
     */
    public BigDecimal localTaxDue(String kind, int year) {
      return lines.stream().filter(l -> l.section() == Section.LOCAL_TAX && l.figurative() != null
              && l.quantity() != null && l.quantity().intValue() == year
              && l.description().toLowerCase(Locale.ROOT).contains(kind))
          .map(Line::figurative).reduce(BigDecimal::add).orElse(null);
    }

    public BigDecimal earnings(Category category) {
      return lines.stream().filter(l -> l.section() == Section.PAY && l.category() == category)
          .map(Line::earning).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** the TFR of the month paid to a pension fund (not the INPS treasury fund) */
    public BigDecimal tfrToFund() {
      return tfr(false);
    }

    /** the TFR of the month paid to the INPS treasury fund */
    public BigDecimal tfrToTreasury() {
      return tfr(true);
    }

    private BigDecimal tfr(boolean treasury) {
      return lines.stream().filter(l -> l.category() == Category.TFR && l.description().contains("Tesor") == treasury)
          .map(l -> l.figurative() != null ? l.figurative() : l.earning()).filter(java.util.Objects::nonNull)
          .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal localTax(String kind) {
      return lines.stream().filter(l -> l.section() == Section.LOCAL_TAX
              && l.description().toLowerCase(Locale.ROOT).contains(kind))
          .map(Line::deduction).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
  }

  /** the right edge of each column of the lines */
  private static final float QUANTITY = 273;
  private static final float BASE = 344;
  private static final float FIGURATIVE = 424;
  private static final float DEDUCTION = 500;
  private static final float EARNING = 569;
  /** the right edge of the figures under the totals */
  private static final float TAXABLE = 326;
  private static final float NET = 533;
  private static final float TFR_FUND_YEAR = 292;
  private static final float TAX_NET = 569;
  /** the year-end adjustment of the income tax, a credit or a debit, in the row of the social security figures */
  private static final float ADJUSTMENT_CREDIT = 254;
  private static final float ADJUSTMENT_DEBIT = 303;
  private static final float SLACK = 8;

  private static final Map<String, Integer> MONTHS = Map.ofEntries(Map.entry("gennaio", 1), Map.entry("febbraio", 2),
      Map.entry("marzo", 3), Map.entry("aprile", 4), Map.entry("maggio", 5), Map.entry("giugno", 6),
      Map.entry("luglio", 7), Map.entry("agosto", 8), Map.entry("settembre", 9), Map.entry("ottobre", 10),
      Map.entry("novembre", 11), Map.entry("dicembre", 12));
  private static final Pattern PERIOD = Pattern.compile(
      "(?i)(gennaio|febbraio|marzo|aprile|maggio|giugno|luglio|agosto|settembre|ottobre|novembre|dicembre)\\W*(\\d{4})");
  private static final Pattern AMOUNT = Pattern.compile("-?\\d{1,3}(\\.\\d{3})*,\\d{2,5}-?|-?\\d+(\\.\\d{2})");
  private static final Pattern YEAR = Pattern.compile("\\d{4}");
  private static final Pattern PAY_DAY = Pattern.compile("Data valuta:\\s*(\\d{2}-\\d{2}-\\d{4})");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  private PayslipPdf() {
  }

  /** the markers of the layout: the title of the payslip and the head of its lines */
  public static final String TITLE = "LIBRO UNICO DEL LAVORO";
  public static final String LINES = "VOCI RETRIBUTIVE";

  /** whether the text of a PDF is a payslip of this layout */
  public static boolean is(IntesaPdf.Pages pages) {
    return is(String.join(" ", pages.items().stream().map(IntesaPdf.Item::text).toList()));
  }

  /** whether a text (the pieces or the plain text of the pages) has the markers of a payslip of this layout */
  public static boolean is(String text) {
    return text != null && text.contains(TITLE) && text.contains(LINES);
  }

  public static Slip read(byte[] pdf) throws IOException {
    return read(IntesaPdf.read(pdf));
  }

  public static Slip read(IntesaPdf.Pages pages) {
    if (!is(pages)) {
      throw new IllegalArgumentException("NOT_A_PAYSLIP");
    }
    List<List<IntesaPdf.Item>> rows = rows(pages.items());
    String employer = null;
    Integer year = null;
    Integer month = null;
    boolean thirteenth = false;
    LocalDate payDay = null;
    Section section = null;
    boolean footer = false;
    String block = null;
    List<Line> lines = new ArrayList<>();
    BigDecimal gross = null;
    BigDecimal deductions = null;
    BigDecimal net = null;
    BigDecimal taxable = null;
    BigDecimal incomeTax = null;
    BigDecimal tfrFundYear = null;
    BigDecimal taxAdjustment = null;
    Section resume = null;
    boolean periodNext = false;
    boolean employerNext = false;
    for (List<IntesaPdf.Item> row : rows) {
      String text = String.join(" ", row.stream().map(IntesaPdf.Item::text).toList());
      Matcher pay = PAY_DAY.matcher(text);
      if (pay.find() && payDay == null) {
        payDay = LocalDate.parse(pay.group(1), DAY);
      }
      if (text.contains(TITLE)) {
        // a page more: its lines go on in the section where the page before stopped
        employerNext = employer == null;
        resume = section != null ? section : resume;
        section = null;
        footer = false;
        block = null;
        continue;
      }
      if (employerNext) {
        IntesaPdf.Item first = row.getFirst();
        if (first.x0() < 60 && !isNumber(first.text())) {
          employer = first.text().strip();
          employerNext = false;
        }
      }
      if (text.contains("Periodo Competenza")) {
        periodNext = month == null;
        continue;
      }
      if (periodNext) {
        String right = String.join(" ", row.stream().filter(i -> i.x0() > 300).map(IntesaPdf.Item::text).toList());
        Matcher m = PERIOD.matcher(right);
        if (m.find()) {
          month = MONTHS.get(m.group(1).toLowerCase(Locale.ROOT));
          year = Integer.parseInt(m.group(2));
          thirteenth = right.toLowerCase(Locale.ROOT).contains("tredicesima");
          periodNext = false;
        }
        continue;
      }
      // the lines
      if (text.startsWith("Variabili") && resume != null) {
        section = resume;
        continue;
      }
      if (text.contains(LINES)) {
        section = Section.PAY;
        continue;
      }
      if (text.contains("TRATTENUTE PREVIDENZIALI")) {
        section = Section.SOCIAL;
        continue;
      }
      if (text.contains("ADDIZIONALI") && text.contains("IMPON")) {
        section = Section.LOCAL_TAX;
        continue;
      }
      if (text.contains("IMPOSTA SUL REDDITO DEL MESE")) {
        section = Section.INCOME_TAX;
        continue;
      }
      if (text.contains("CTB. DED.")) {
        continue;
      }
      if (text.contains("Descrizione Imponibile Fiscale")) {
        resume = section != null ? section : resume;
        section = null;
        footer = true;
        block = "totals";
        continue;
      }
      if (section != null) {
        Line line = line(section, row);
        if (line != null) {
          lines.add(line);
        }
        continue;
      }
      if (!footer) {
        continue;
      }
      // the figures under the lines: the label of a block, then its figures
      if (text.contains("Emolumenti correnti")) {
        taxable = at(row, TAXABLE);
        continue;
      }
      if (text.contains("NETTO") && row.size() == 1) {
        block = "net";
        continue;
      }
      if (text.contains("Accant. TFR")) {
        block = "tfr";
        continue;
      }
      if (text.contains("Imposta Netta")) {
        block = "tax";
        continue;
      }
      if (text.contains("Imponibile Fiscale Annuo")) {
        block = null;
        continue;
      }
      if (text.contains("Imp. INPS Progr.")) {
        block = "inps";
        continue;
      }
      if (text.contains("Maturate") || text.contains("FERIE")) {
        block = null;
        continue;
      }
      if (block == null) {
        continue;
      }
      switch (block) {
        case "totals" -> {
          if (at(row, EARNING) != null || at(row, DEDUCTION) != null) {
            deductions = at(row, DEDUCTION);
            gross = at(row, EARNING);
          }
        }
        case "net", "tfr" -> {
          if (at(row, NET) != null) {
            net = at(row, NET);
          }
          if ("tfr".equals(block)) {
            tfrFundYear = at(row, TFR_FUND_YEAR);
          }
        }
        case "tax" -> incomeTax = at(row, TAX_NET);
        case "inps" -> {
          BigDecimal debit = at(row, ADJUSTMENT_DEBIT);
          BigDecimal credit = at(row, ADJUSTMENT_CREDIT);
          taxAdjustment = debit == null && credit == null ? null
              : (debit == null ? BigDecimal.ZERO : debit).subtract(credit == null ? BigDecimal.ZERO : credit);
        }
        default -> {
        }
      }
      if (!"totals".equals(block) && !"net".equals(block)) {
        block = null;
      }
    }
    if (year == null || month == null) {
      throw new IllegalArgumentException("PAYSLIP_PERIOD");
    }
    if (gross == null || net == null) {
      throw new IllegalArgumentException("PAYSLIP_TOTALS");
    }
    deductions = deductions == null ? BigDecimal.ZERO : deductions;
    List<String> problems = new ArrayList<>();
    // what a contribution or a local tax gives back (an exemption) lowers the deductions, it is not pay
    BigDecimal earned = BigDecimal.ZERO;
    BigDecimal taken = taxAdjustment == null ? BigDecimal.ZERO : taxAdjustment;
    for (Line l : lines) {
      boolean netted = l.section() == Section.SOCIAL || l.section() == Section.LOCAL_TAX;
      if (l.earning() != null && netted) {
        taken = taken.subtract(l.earning());
      } else if (l.earning() != null) {
        earned = earned.add(l.earning());
      }
      taken = l.deduction() == null ? taken : taken.add(l.deduction());
    }
    if (earned.compareTo(gross) != 0) {
      problems.add("EARNINGS " + earned.subtract(gross).toPlainString());
    }
    BigDecimal tax = incomeTax == null ? BigDecimal.ZERO : incomeTax;
    if (taken.add(tax).compareTo(deductions) != 0) {
      problems.add("DEDUCTIONS " + taken.add(tax).subtract(deductions).toPlainString());
    }
    BigDecimal withheld = incomeTax == null && taxAdjustment == null ? null
        : tax.add(taxAdjustment == null ? BigDecimal.ZERO : taxAdjustment);
    if (gross.subtract(deductions).compareTo(net) != 0) {
      problems.add("NET " + gross.subtract(deductions).subtract(net).toPlainString());
    }
    return new Slip(employer, year, month, thirteenth, payDay, gross, deductions, net, taxable, withheld, tfrFundYear,
        List.copyOf(lines), List.copyOf(problems));
  }

  /** a line of a section: a code and a description on the left, amounts in the columns; null: no amount */
  private static Line line(Section section, List<IntesaPdf.Item> row) {
    List<String> words = new ArrayList<>();
    String code = null;
    BigDecimal quantity = null;
    BigDecimal base = null;
    BigDecimal rate = null;
    BigDecimal figurative = null;
    BigDecimal deduction = null;
    BigDecimal earning = null;
    boolean any = false;
    for (IntesaPdf.Item i : row) {
      String t = i.text().strip();
      if (i.x1() < 250 && !(i.x1() > QUANTITY - 30 && isNumber(t))) {
        if (i.x0() < 50 && code == null && words.isEmpty()) {
          // the code, alone or at the start of the description
          int space = t.indexOf(' ');
          code = space < 0 ? t : t.substring(0, space);
          if (space > 0) {
            words.add(t.substring(space + 1).strip());
          }
        } else {
          words.add(t);
        }
        continue;
      }
      if (!isNumber(t)) {
        continue;
      }
      BigDecimal v = number(t);
      if (near(i, QUANTITY)) {
        quantity = v;
      } else if (near(i, BASE)) {
        base = v;
      } else if (near(i, FIGURATIVE)) {
        if (section == Section.SOCIAL) {
          rate = v;
        } else {
          figurative = v;
        }
      } else if (near(i, DEDUCTION)) {
        deduction = v;
      } else if (near(i, EARNING)) {
        earning = v;
      } else {
        continue;
      }
      any = true;
    }
    if (!any || words.isEmpty()) {
      return null;
    }
    String description = String.join(" ", words);
    return new Line(section, code, description, category(section, description), quantity, base, rate, figurative,
        deduction, earning);
  }

  static Category category(Section section, String description) {
    if (section != Section.PAY) {
      return Category.OTHER;
    }
    String d = description.toLowerCase(Locale.ROOT);
    if (d.contains("tredicesima")) {
      return Category.THIRTEENTH;
    }
    if (d.contains("straordinario") || d.contains("maggiorazione")) {
      return Category.OVERTIME;
    }
    if (d.contains("tfr")) {
      return Category.TFR;
    }
    if (d.contains("una tantum") || d.contains("perequativo") || d.contains("recognition") || d.contains("premio")
        || d.contains("bonus")) {
      return Category.BONUS;
    }
    if (d.contains("benefit") || d.contains("buono pasto") || d.contains("b.spesa")) {
      return Category.BENEFIT;
    }
    if (d.contains("retribuzione") || d.contains("festivit") || d.contains("ferie") || d.contains("r.o.l")) {
      return Category.BASE;
    }
    return Category.OTHER;
  }

  /** the pieces by page and line, each line from left to right */
  static List<List<IntesaPdf.Item>> rows(List<IntesaPdf.Item> items) {
    List<IntesaPdf.Item> sorted = new ArrayList<>(items);
    sorted.sort(java.util.Comparator.comparingInt(IntesaPdf.Item::page).thenComparing(IntesaPdf.Item::y)
        .thenComparing(IntesaPdf.Item::x0));
    List<List<IntesaPdf.Item>> rows = new ArrayList<>();
    for (IntesaPdf.Item i : sorted) {
      List<IntesaPdf.Item> last = rows.isEmpty() ? null : rows.getLast();
      if (last != null && last.getFirst().page() == i.page() && Math.abs(last.getFirst().y() - i.y()) < 2.5f) {
        last.add(i);
      } else {
        List<IntesaPdf.Item> row = new ArrayList<>();
        row.add(i);
        rows.add(row);
      }
    }
    rows.forEach(r -> r.sort(java.util.Comparator.comparing(IntesaPdf.Item::x0)));
    return rows;
  }

  private static boolean near(IntesaPdf.Item i, float right) {
    return Math.abs(i.x1() - right) <= SLACK;
  }

  /** the amount whose right edge is at {@code right}; null: none */
  static BigDecimal at(List<IntesaPdf.Item> row, float right) {
    for (IntesaPdf.Item i : row) {
      if (near(i, right) && isNumber(i.text().strip())) {
        return number(i.text().strip());
      }
    }
    return null;
  }

  static boolean isNumber(String t) {
    return AMOUNT.matcher(t).matches() || YEAR.matcher(t).matches();
  }

  /** an Italian amount: 1.234,56 (a minus before or after), or a plain 1234.56 */
  static BigDecimal number(String t) {
    String s = t.strip();
    boolean minus = s.startsWith("-") || s.endsWith("-");
    s = s.replace("-", "");
    if (s.contains(",")) {
      s = s.replace(".", "").replace(',', '.');
    }
    BigDecimal v = new BigDecimal(s);
    return minus ? v.negate() : v;
  }
}
