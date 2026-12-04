package com.rondinella.moneymanageapi.pension;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The yearly statement of an open pension fund ("Prospetto delle prestazioni pensionistiche - fase di accumulo", the
 * COVIP layout, with the table of operations of the Intesa Sanpaolo Assicurazioni open funds): the year, the value at
 * the start and at the end, what was paid in since the start and in the year by source, the units of each compartment
 * at the end of the year, and every operation of the year with its columns (own and employer contributions, TFR,
 * other, out, fees, invested, unit value, units). The columns are found by the titles of the table, not by fixed
 * positions. Who the member is (name, fiscal code, address, member number) is never read.
 */
public final class PensionStatementPdf {

  /** the markers of the layout, all in the first three pages */
  public static final String TITLE = "Prospetto delle prestazioni pensionistiche";
  public static final String PHASE = "fase di accumulo";
  public static final String OPEN_FUND = "FONDO PENSIONE APERTO";
  public static final String POSITION = "Sviluppo della posizione individuale";

  /** CONTRIBUTION; PENDING: paid in, not invested yet at the end of the year; OTHER: anything else (a switch...) */
  public enum Kind { CONTRIBUTION, PENDING, OTHER }

  /** what was paid in by source, taken out, and the net result of the management; null: not printed */
  public record Totals(BigDecimal employee, BigDecimal employer, BigDecimal tfr, BigDecimal other,
                       BigDecimal withdrawn, BigDecimal result) {
  }

  public record Holding(String compartment, BigDecimal units, BigDecimal nav, BigDecimal value) {
  }

  /** one operation; amounts never null (zero when empty), fees positive, nav and units null when not printed */
  public record Movement(Kind kind, String label, LocalDate day, String compartment, BigDecimal employee,
                         BigDecimal employer, BigDecimal tfr, BigDecimal other, BigDecimal outflow, BigDecimal fees,
                         BigDecimal invested, BigDecimal nav, BigDecimal units) {
  }

  /** a statement; {@code problems}: what does not add up (its operations against the total row, the holdings) */
  public record Statement(String fund, String provider, int year, LocalDate startDay, BigDecimal startValue,
                          LocalDate day, BigDecimal value, Totals sinceStart, Totals inYear, List<Holding> holdings,
                          List<Movement> movements, List<String> problems) {
  }

  private enum Column { EMPLOYEE, EMPLOYER, TFR, OTHER, OUTFLOW, FEES, INVESTED, NAV, UNITS }

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
  private static final Pattern NUMBER = Pattern.compile("^\\(?-?\\d{1,3}(?:\\.\\d{3})*,\\d+\\)?(?: euro)?$");
  private static final Pattern AMOUNT = Pattern.compile("-?\\d{1,3}(?:\\.\\d{3})*,\\d+");
  private static final Pattern DATE = Pattern.compile("^\\d{2}/\\d{2}/\\d{4}$");
  private static final Pattern YEAR = Pattern.compile("fase di accumulo\\s*\\(Anno (\\d{4})\\)");
  private static final Pattern POSITION_AT = Pattern.compile(
      "Posizione individuale al (\\d{2}/\\d{2}/\\d{4}) (-?\\d{1,3}(?:\\.\\d{3})*,\\d{2}) euro");
  private static final Pattern PROVIDER = Pattern.compile("Soggetto istitutore:\\s*([^\\n]+)");
  /** the lines of "how your position was made", longest first (one can end with another) */
  private static final Map<String, String> LABELS = new LinkedHashMap<>();

  static {
    LABELS.put("trasferimenti da altra forma pensionistica", "other");
    LABELS.put("risultato netto della gestione", "result");
    LABELS.put("contributi datore di lavoro", "employer");
    LABELS.put("reintegri di anticipazioni", "other");
    LABELS.put("contributi lavoratore", "employee");
    LABELS.put("premi di risultato", "other");
    LABELS.put("riscatti parziali", "withdrawn");
    LABELS.put("anticipazioni", "withdrawn");
    LABELS.put("rita", "withdrawn");
    LABELS.put("tfr", "tfr");
  }

  /** how far from the date line the wrapped lines of an operation are */
  private static final float BAND = 6;
  private static final float LABEL_BAND = 9;
  /** below the first title of the table, how far its titles go */
  private static final float HEAD_DEPTH = 26;
  /** how far from the centre of its column a figure may be */
  private static final float MAX_OFF = 30;

  private PensionStatementPdf() {
  }

  /** whether the text of a PDF (its first pages) is a statement of this layout */
  public static boolean is(String text) {
    return text != null && text.contains(TITLE) && text.contains(PHASE) && text.contains(OPEN_FUND)
        && text.contains(POSITION);
  }

  public static boolean is(IntesaPdf.Pages pages) {
    return is(String.join(" ", pages.items().stream().map(IntesaPdf.Item::text).toList()));
  }

  public static Statement read(byte[] pdf) throws IOException {
    return read(IntesaPdf.read(pdf));
  }

  public static Statement read(IntesaPdf.Pages pages) {
    if (!is(pages)) {
      throw new IllegalArgumentException("NOT_A_STATEMENT");
    }
    List<IntesaPdf.Item> items = pages.items();
    List<List<IntesaPdf.Item>> rows = rows(items);
    List<String> texts = rows.stream().map(PensionStatementPdf::text).toList();
    String all = String.join("\n", texts);

    Matcher y = YEAR.matcher(all);
    Integer year = y.find() ? Integer.parseInt(y.group(1)) : null;
    LocalDate startDay = null;
    BigDecimal startValue = null;
    LocalDate day = null;
    BigDecimal value = null;
    int positions = 0;
    Matcher p = POSITION_AT.matcher(all);
    while (p.find()) {
      if (positions++ == 0) {
        startDay = LocalDate.parse(p.group(1), DAY);
        startValue = number(p.group(2));
      }
      day = LocalDate.parse(p.group(1), DAY);
      value = number(p.group(2));
    }
    if (positions < 2) {
      startDay = null;
      startValue = null;
    }
    if (day == null || value == null) {
      throw new IllegalArgumentException("NO_POSITION");
    }
    if (year == null) {
      year = day.getYear();
    }
    Matcher provider = PROVIDER.matcher(all);

    List<String> problems = new ArrayList<>();
    Totals[] totals = totals(texts);
    List<Holding> holdings = holdings(texts);
    if (!holdings.isEmpty()) {
      BigDecimal sum = holdings.stream().map(Holding::value).reduce(BigDecimal.ZERO, BigDecimal::add);
      if (sum.compareTo(value) != 0) {
        problems.add("HOLDINGS " + sum.toPlainString() + " <> " + value.toPlainString());
      }
    }
    List<Movement> movements = movements(items, problems);
    return new Statement(fund(rows), provider.find() ? cut(provider.group(1).strip(), 100) : null, year, startDay,
        startValue, day, value, totals[0], totals[1], holdings, movements, List.copyOf(problems));
  }

  // ---------------------------------------------------------------- parts

  /** the name printed under "FONDO PENSIONE APERTO" on the first page that has it alone on a line */
  private static String fund(List<List<IntesaPdf.Item>> rows) {
    for (int i = 0; i + 1 < rows.size(); i++) {
      List<IntesaPdf.Item> row = rows.get(i);
      if (row.size() == 1 && row.getFirst().text().strip().equals(OPEN_FUND)) {
        for (IntesaPdf.Item next : rows.get(i + 1)) {
          if (next.page() == row.getFirst().page() && Math.abs(next.x0() - row.getFirst().x0()) < 10
              && next.text().matches(".*\\p{L}.*")) {
            return cut(next.text().strip(), 100);
          }
        }
      }
    }
    return null;
  }

  /** since the start [0] and in the year [1], from the lines under "Sviluppo della posizione individuale" */
  private static Totals[] totals(List<String> texts) {
    Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
    boolean on = false;
    for (String t : texts) {
      if (t.contains(POSITION)) {
        on = true;
        continue;
      }
      if (!on) {
        continue;
      }
      if (t.startsWith("Posizione individuale al")) {
        break;
      }
      List<String> amounts = new ArrayList<>();
      Matcher m = AMOUNT.matcher(t);
      int first = -1;
      while (m.find()) {
        first = first < 0 ? m.start() : first;
        amounts.add(m.group());
      }
      if (amounts.size() != 2) {
        continue;
      }
      String label = t.substring(0, first).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L} ]", " ")
          .replaceAll("\\s+", " ").strip();
      for (Map.Entry<String, String> e : LABELS.entrySet()) {
        if (label.endsWith(e.getKey())) {
          BigDecimal[] s = sums.computeIfAbsent(e.getValue(), k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
          s[0] = s[0].add(number(amounts.get(0)));
          s[1] = s[1].add(number(amounts.get(1)));
          break;
        }
      }
    }
    Totals[] out = new Totals[2];
    for (int i = 0; i < 2; i++) {
      int k = i;
      java.util.function.Function<String, BigDecimal> get = name -> sums.containsKey(name) ? sums.get(name)[k] : null;
      out[i] = new Totals(get.apply("employee"), get.apply("employer"), get.apply("tfr"), get.apply("other"),
          get.apply("withdrawn"), get.apply("result"));
    }
    return out;
  }

  /** the lines of the compartments under "Posizione individuale a fine": the last four figures are the year end's */
  private static List<Holding> holdings(List<String> texts) {
    List<Holding> out = new ArrayList<>();
    boolean on = false;
    for (String t : texts) {
      if (t.contains("Posizione individuale a fine")) {
        on = true;
        continue;
      }
      if (!on) {
        continue;
      }
      if (t.startsWith("TOTALE")) {
        break;
      }
      List<String> amounts = new ArrayList<>();
      Matcher m = AMOUNT.matcher(t);
      int first = -1;
      while (m.find()) {
        first = first < 0 ? m.start() : first;
        amounts.add(m.group());
      }
      if (amounts.size() < 4 || first <= 0) {
        continue;
      }
      int n = amounts.size();
      out.add(new Holding(cut(t.substring(0, first).strip(), 100), number(amounts.get(n - 3)),
          number(amounts.get(n - 2)), number(amounts.get(n - 1))));
    }
    return out;
  }

  /**
   * The operations of the table "Dettaglio delle operazioni": one per date in the first columns. An amount that does
   * not fit its cell is printed over two lines around the date line, so every figure within {@link #BAND} of the date
   * line belongs to it, in the column whose title it is under. The row TOTALE checks the columns.
   */
  private static List<Movement> movements(List<IntesaPdf.Item> items, List<String> problems) {
    IntesaPdf.Item head = null;
    for (IntesaPdf.Item i : items) {
      if (i.text().startsWith("Tipologia") && items.stream().anyMatch(o -> o.page() == i.page()
          && Math.abs(o.y() - i.y()) < 3 && o.text().startsWith("Ammontare"))) {
        head = i;
        break;
      }
    }
    if (head == null) {
      problems.add("NO_OPERATIONS");
      return List.of();
    }
    IntesaPdf.Item h = head;
    List<IntesaPdf.Item> titles = items.stream().filter(i -> i.page() == h.page() && i.y() >= h.y() - 3
        && i.y() <= h.y() + HEAD_DEPTH).toList();
    Map<Column, Float> centre = new EnumMap<>(Column.class);
    List<IntesaPdf.Item> contr = titles.stream().filter(i -> i.text().strip().equals("Contr."))
        .sorted(Comparator.comparing(IntesaPdf.Item::x0)).toList();
    if (contr.size() == 2) {
      centre.put(Column.EMPLOYEE, mid(contr.get(0)));
      centre.put(Column.EMPLOYER, mid(contr.get(1)));
    }
    title(titles, "TFR", Column.TFR, centre);
    title(titles, "Altro", Column.OTHER, centre);
    title(titles, "Uscite", Column.OUTFLOW, centre);
    title(titles, "Spese", Column.FEES, centre);
    title(titles, "Ammontare", Column.INVESTED, centre);
    title(titles, "Val.", Column.NAV, centre);
    title(titles, "N.", Column.UNITS, centre);
    if (centre.size() != Column.values().length) {
      problems.add("NO_COLUMNS");
      return List.of();
    }
    float firstColumn = centre.get(Column.EMPLOYEE) - 40;
    float bottom = h.y() + HEAD_DEPTH;
    IntesaPdf.Item total = items.stream().filter(i -> after(i, h.page(), bottom) && i.text().strip().equals("TOTALE")
        && mid(i) < firstColumn).findFirst().orElse(null);
    List<Movement> out = new ArrayList<>();
    for (IntesaPdf.Item d : items) {
      if (!after(d, h.page(), bottom) || (total != null && !before(d, total)) || mid(d) >= firstColumn
          || !DATE.matcher(d.text().strip()).matches()) {
        continue;
      }
      Map<Column, BigDecimal> figures = figures(items, d, centre, problems);
      StringBuilder label = new StringBuilder();
      StringBuilder compartment = new StringBuilder();
      for (IntesaPdf.Item i : items) {
        if (i.page() != d.page()) {
          continue;
        }
        if (Math.abs(i.y() - d.y()) <= LABEL_BAND && i.x1() <= d.x0()) {
          label.append(label.isEmpty() ? "" : " ").append(i.text().strip());
        } else if (Math.abs(i.y() - d.y()) <= BAND && i.x0() >= d.x1() && mid(i) < centre.get(Column.EMPLOYEE) - 25
            && !NUMBER.matcher(i.text().strip()).matches()) {
          compartment.append(compartment.isEmpty() ? "" : " ").append(i.text().strip());
        }
      }
      String l = label.toString().replaceAll("\\s+", " ").strip();
      String low = l.toLowerCase(Locale.ROOT);
      Kind kind = low.contains("non ancora") ? Kind.PENDING : low.startsWith("contribut") ? Kind.CONTRIBUTION : Kind.OTHER;
      Movement m = new Movement(kind, cut(l.isEmpty() ? "-" : l, 100), LocalDate.parse(d.text().strip(), DAY),
          compartment.isEmpty() ? null : cut(compartment.toString(), 100), zero(figures, Column.EMPLOYEE),
          zero(figures, Column.EMPLOYER), zero(figures, Column.TFR), zero(figures, Column.OTHER),
          zero(figures, Column.OUTFLOW), zero(figures, Column.FEES).abs(), zero(figures, Column.INVESTED),
          positive(figures.get(Column.NAV)), positive(figures.get(Column.UNITS)));
      if (kind == Kind.CONTRIBUTION && m.employee().add(m.employer()).add(m.tfr()).add(m.other()).subtract(m.fees())
          .compareTo(m.invested()) != 0) {
        problems.add("ROW " + m.day() + " does not add up");
      }
      out.add(m);
    }
    if (total == null) {
      problems.add("NO_TOTAL");
    } else {
      Map<Column, BigDecimal> sums = figures(items, total, centre, problems);
      check(sums, Column.EMPLOYEE, out.stream().map(Movement::employee), problems);
      check(sums, Column.EMPLOYER, out.stream().map(Movement::employer), problems);
      check(sums, Column.TFR, out.stream().map(Movement::tfr), problems);
      check(sums, Column.OTHER, out.stream().map(Movement::other), problems);
      check(sums, Column.OUTFLOW, out.stream().map(Movement::outflow), problems);
      check(sums, Column.INVESTED, out.stream().map(Movement::invested), problems);
    }
    return out;
  }

  /** the figures of the operation (or total row) whose first column is {@code d}, by column */
  private static Map<Column, BigDecimal> figures(List<IntesaPdf.Item> items, IntesaPdf.Item d,
                                                 Map<Column, Float> centre, List<String> problems) {
    Map<Column, BigDecimal> out = new EnumMap<>(Column.class);
    for (IntesaPdf.Item i : items) {
      String t = i.text().strip();
      if (i.page() != d.page() || Math.abs(i.y() - d.y()) > BAND || i.x0() < d.x1() || !NUMBER.matcher(t).matches()) {
        continue;
      }
      float x = mid(i);
      Column best = null;
      float off = Float.MAX_VALUE;
      for (Map.Entry<Column, Float> c : centre.entrySet()) {
        float o = Math.abs(c.getValue() - x);
        if (o < off) {
          off = o;
          best = c.getKey();
        }
      }
      if (off > MAX_OFF) {
        continue;
      }
      if (out.put(best, number(t)) != null) {
        problems.add("TWO FIGURES IN " + best + " ON " + d.text().strip());
      }
    }
    return out;
  }

  private static void check(Map<Column, BigDecimal> total, Column c, java.util.stream.Stream<BigDecimal> values,
                            List<String> problems) {
    BigDecimal printed = total.get(c);
    if (printed == null) {
      return;
    }
    BigDecimal sum = values.reduce(BigDecimal.ZERO, BigDecimal::add);
    if (sum.compareTo(printed) != 0) {
      problems.add(c + " " + sum.toPlainString() + " <> " + printed.toPlainString());
    }
  }

  private static void title(List<IntesaPdf.Item> titles, String text, Column c, Map<Column, Float> centre) {
    titles.stream().filter(i -> i.text().strip().equals(text) || i.text().strip().startsWith(text + " ")).findFirst()
        .ifPresent(i -> centre.put(c, i.text().strip().equals(text) ? mid(i) : i.x0() + 10));
  }

  private static boolean after(IntesaPdf.Item i, int page, float y) {
    return i.page() > page || (i.page() == page && i.y() > y);
  }

  private static boolean before(IntesaPdf.Item i, IntesaPdf.Item end) {
    return i.page() < end.page() || (i.page() == end.page() && i.y() < end.y() - BAND);
  }

  private static float mid(IntesaPdf.Item i) {
    return (i.x0() + i.x1()) / 2;
  }

  private static BigDecimal zero(Map<Column, BigDecimal> figures, Column c) {
    return figures.getOrDefault(c, BigDecimal.ZERO.setScale(2));
  }

  /** a unit value or a number of units: zero means not printed */
  private static BigDecimal positive(BigDecimal v) {
    return v == null || v.signum() == 0 ? null : v;
  }

  // ---------------------------------------------------------------- text

  /** the pieces by page and line (within 2 points), each line from left to right */
  private static List<List<IntesaPdf.Item>> rows(List<IntesaPdf.Item> items) {
    List<List<IntesaPdf.Item>> out = new ArrayList<>();
    List<IntesaPdf.Item> current = null;
    for (IntesaPdf.Item i : items) {
      if (i.image()) {
        continue;
      }
      if (current == null || current.getFirst().page() != i.page() || Math.abs(i.y() - current.getFirst().y()) > 2) {
        current = new ArrayList<>();
        out.add(current);
      }
      current.add(i);
    }
    out.forEach(r -> r.sort(Comparator.comparing(IntesaPdf.Item::x0)));
    return out;
  }

  private static String text(List<IntesaPdf.Item> row) {
    return String.join(" ", row.stream().map(i -> i.text().strip()).toList()).replaceAll("\\s+", " ").strip();
  }

  /** "1.234,56", "(10,00)" (negative), "17,669 euro" */
  static BigDecimal number(String text) {
    String t = text.replace("euro", "").strip();
    boolean negative = t.startsWith("(") && t.endsWith(")");
    t = t.replace("(", "").replace(")", "").replace(".", "").replace(',', '.');
    BigDecimal v = new BigDecimal(t);
    return negative ? v.negate() : v;
  }

  private static String cut(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max);
  }
}
