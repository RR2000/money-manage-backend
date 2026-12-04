package com.rondinella.moneymanageapi.banktransactions.intesa;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf.Item;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An Intesa Sanpaolo quarterly statement read from the pieces of its pages ({@link IntesaPdf}): the sections "Dettaglio
 * movimenti del conto corrente" and "Dettaglio movimenti del XME Salvadanaio", each with its opening balance ("Saldo
 * iniziale al"), its movements (a line that starts with the day of the operation, the amount in the debit or in the
 * credit column), the bank's totals ("Totali") and its closing balance ("Saldo finale al"). Pure: nothing is guessed,
 * a line that cannot be read is listed as doubtful.
 * <p>
 * When the titles of the sections are not text (they are images in some statements), the first "Saldo iniziale al" is
 * the account and the second the Salvadanaio.
 */
public final class IntesaStatement {

  public enum Part { ACCOUNT, SALVADANAIO }

  /** a movement: day of the operation, description (first line and up to three details), amount (+ in, - out) */
  public record Movement(LocalDate day, String description, BigDecimal amount, int page) {
  }

  /** a line that could not be read: no amount, two amounts, an amount not readable, an amount without a day */
  public record Doubt(LocalDate day, int page, String reason, String description) {
  }

  /**
   * One section. {@code closing} null when the statement does not print it in a way that can be read (then it is
   * worked out from the opening and the totals, and checked against the next quarter's opening).
   */
  public record Section(Part part, LocalDate openingDay, BigDecimal opening, List<Movement> movements,
                        BigDecimal bankDebits, BigDecimal bankCredits, LocalDate closingDay, BigDecimal closing,
                        List<Doubt> doubts) {

    public BigDecimal debits() {
      return movements.stream().map(Movement::amount).filter(a -> a.signum() < 0).map(BigDecimal::negate)
          .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal credits() {
      return movements.stream().map(Movement::amount).filter(a -> a.signum() > 0)
          .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** the closing printed, else opening + credits - debits (null without an opening) */
    public BigDecimal closingOrComputed() {
      if (closing != null) {
        return closing;
      }
      return opening == null ? null : opening.add(credits()).subtract(debits());
    }
  }

  public record Statement(IntesaPdf.Kind kind, Map<Part, Section> sections) {

    public Section account() {
      return sections.get(Part.ACCOUNT);
    }

    /** the first day of the period (the day of the opening balance of the account) */
    public LocalDate from() {
      Section s = account() != null ? account() : sections.values().stream().findFirst().orElse(null);
      return s == null ? null : s.openingDay();
    }

    /** the last day: the day of the closing balance, else the end of the quarter after the opening */
    public LocalDate to() {
      Section s = account() != null ? account() : sections.values().stream().findFirst().orElse(null);
      if (s == null || s.openingDay() == null) {
        return null;
      }
      if (s.closingDay() != null) {
        return s.closingDay();
      }
      LocalDate first = s.openingDay().plusDays(1);
      int quarterEndMonth = ((first.getMonthValue() - 1) / 3) * 3 + 3;
      return LocalDate.of(first.getYear(), quarterEndMonth, 1).plusMonths(1).minusDays(1);
    }

    /** e.g. 2024Q4 */
    public String quarter() {
      LocalDate to = to();
      return to == null ? null : to.getYear() + "Q" + ((to.getMonthValue() - 1) / 3 + 1);
    }
  }

  // the layout: the day of the operation at the left; the description from x 140; the amounts right aligned, the
  // debits ending at about x 432, the credits at about x 531
  private static final float DAY_MAX_X = 60;
  private static final float DESCRIPTION_MIN_X = 140;
  private static final float DESCRIPTION_MAX_X = 345;
  private static final float DEBIT_MIN = 405;
  private static final float DEBIT_MAX = 445;
  private static final float CREDIT_MIN = 500;
  private static final float CREDIT_MAX = 545;
  private static final float BALANCE_MIN_X = 120;
  /** pieces closer than this (points) are on the same line */
  private static final float SAME_LINE = 3.5f;
  private static final int MAX_DETAILS = 3;
  private static final int MAX_DESCRIPTION = 250;

  private static final Pattern DAY = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})$");
  private static final Pattern DAY_IN = Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})");
  // the euro sign after it: "€", or "?" in the font of private codes (no phrase of the layout teaches it)
  private static final Pattern AMOUNT = Pattern.compile("^([+-]?)(\\d{1,3}(?:[.\\x19]\\d{3})+|\\d+),(\\d{2})[€?]?$");
  private static final Pattern DETAIL = Pattern.compile(
      "^(MITT\\.:|BENEF\\.:|PRESSO|A FAVORE DI|DISPOSTO DA|ORDINANTE|EFFETTUATO PRESSO|NOME:)", Pattern.CASE_INSENSITIVE);
  private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd.MM.uuuu");

  /** the line of the opening balance of a section */
  public static final String OPENING_LABEL = "Saldo iniziale al";
  /** the title of a section, when it is text */
  public static final String TITLE_LABEL = "Dettaglio movimenti del";
  /** the head of the movements' columns */
  public static final String COLUMNS_LABEL = "Data Operazione";

  private IntesaStatement() {
  }

  /**
   * Whether the text of some pages (decoded, see {@link IntesaCodes#decodeText}) is the part of a statement this
   * reading needs: a line that starts with {@link #OPENING_LABEL}, and a section title or the head of the columns
   * (the titles are images in some statements).
   */
  public static boolean isStatement(String text) {
    boolean opening = false;
    boolean section = false;
    for (String line : text.split("\\R")) {
      String l = line.strip();
      opening |= starts(l, OPENING_LABEL);
      section |= starts(l, TITLE_LABEL) || starts(l, COLUMNS_LABEL);
    }
    return opening && section;
  }

  /** a line of a page: its pieces from left to right */
  private record Line(int page, float y, List<Item> items) {

    /** the text of the line (no images) */
    String text() {
      StringBuilder b = new StringBuilder();
      for (Item i : items) {
        if (!i.image()) {
          b.append(b.isEmpty() ? "" : " ").append(i.text());
        }
      }
      return b.toString().strip();
    }

    Item first() {
      return items.getFirst();
    }
  }

  private enum State { OPENING, MOVEMENTS, CLOSING, DONE }

  private static final class Builder {
    final Part part;
    State state = State.OPENING;
    LocalDate openingDay;
    BigDecimal opening;
    final List<Movement> movements = new ArrayList<>();
    final List<Doubt> doubts = new ArrayList<>();
    BigDecimal bankDebits;
    BigDecimal bankCredits;
    LocalDate closingDay;
    BigDecimal closing;
    // the movement being read: its day, page, amount, description lines; null amount when it is doubtful
    LocalDate day;
    int page;
    BigDecimal amount;
    String reason;
    final List<String> text = new ArrayList<>();

    Builder(Part part) {
      this.part = part;
    }

    void close() {
      if (day == null) {
        return;
      }
      String description = description(text);
      if (reason == null) {
        movements.add(new Movement(day, description, amount, page));
      } else {
        doubts.add(new Doubt(day, page, reason, description));
      }
      day = null;
      amount = null;
      reason = null;
      text.clear();
    }

    Section build() {
      close();
      return new Section(part, openingDay, opening, List.copyOf(movements), bankDebits, bankCredits, closingDay,
          closing, List.copyOf(doubts));
    }
  }

  public static Statement parse(IntesaPdf.Pages pages) {
    List<Line> lines = lines(pages.items());
    boolean titled = lines.stream().anyMatch(l -> starts(l.text(), TITLE_LABEL));
    Map<Part, Builder> built = new EnumMap<>(Part.class);
    Builder current = null;
    for (Line line : lines) {
      String text = line.text();
      if (titled && starts(text, "Dettaglio ")) {
        if (current != null) {
          current.close();
        }
        Part part = starts(text, "Dettaglio movimenti del conto corrente") ? Part.ACCOUNT
            : starts(text, "Dettaglio movimenti del XME Salvadanaio") ? Part.SALVADANAIO : null;
        current = part == null || built.containsKey(part) ? null : new Builder(part);
        if (current != null) {
          built.put(part, current);
        }
        continue;
      }
      if (!titled && starts(text, OPENING_LABEL) && (current == null || current.state != State.OPENING)) {
        if (current != null) {
          current.close();
        }
        Part part = built.containsKey(Part.ACCOUNT) ? (built.containsKey(Part.SALVADANAIO) ? null : Part.SALVADANAIO)
            : Part.ACCOUNT;
        current = part == null ? null : new Builder(part);
        if (current != null) {
          built.put(part, current);
        }
      }
      if (current == null) {
        continue;
      }
      read(current, line, text);
    }
    if (current != null) {
      current.close();
    }
    Map<Part, Section> sections = new EnumMap<>(Part.class);
    built.forEach((p, b) -> sections.put(p, b.build()));
    return new Statement(pages.kind(), sections);
  }

  private static void read(Builder b, Line line, String text) {
    switch (b.state) {
      case OPENING -> {
        if (starts(text, OPENING_LABEL)) {
          b.openingDay = dayIn(text);
          b.opening = balance(line);
          b.state = State.MOVEMENTS;
        }
      }
      case MOVEMENTS -> {
        if (starts(text, "Totali")) {
          b.close();
          b.bankDebits = column(line, DEBIT_MIN, DEBIT_MAX);
          b.bankCredits = column(line, CREDIT_MIN, CREDIT_MAX);
          b.state = State.CLOSING;
          return;
        }
        LocalDate day = line.first().image() || line.first().x0() > DAY_MAX_X ? null : day(line.first().text());
        List<Item> amounts = line.items().stream().filter(i -> inColumn(i) && amountLike(i)).toList();
        String description = descriptionOf(line);
        if (day != null) {
          b.close();
          b.day = day;
          b.page = line.page();
          if (!description.isEmpty()) {
            b.text.add(description);
          }
          if (amounts.isEmpty()) {
            b.reason = "NO_AMOUNT";
          } else if (amounts.size() > 1) {
            b.reason = "TWO_AMOUNTS";
          } else {
            BigDecimal a = amount(amounts.getFirst());
            if (a == null) {
              b.reason = "AMOUNT_NOT_READABLE";
            } else {
              b.amount = isDebit(amounts.getFirst()) ? a.abs().negate() : a.abs();
            }
          }
          return;
        }
        if (!amounts.isEmpty()) {
          // an amount in the columns without a day: never added to the movement before
          b.close();
          b.doubts.add(new Doubt(null, line.page(), "AMOUNT_WITHOUT_DAY", description));
          return;
        }
        if (b.day != null && line.page() == b.page && !description.isEmpty()
            && b.text.size() <= MAX_DETAILS && (b.text.size() <= 1 || DETAIL.matcher(description).find())) {
          b.text.add(description);
        }
      }
      case CLOSING -> {
        if (starts(text, "Saldo finale al")) {
          LocalDate d = dayIn(text);
          BigDecimal v = balance(line);
          // the first closing after the totals, of a day after the opening (a box with the balance at the end of the
          // last year can follow: it counts only when that is the end of this quarter)
          if (d != null && v != null && (b.openingDay == null || d.isAfter(b.openingDay))) {
            b.closingDay = d;
            b.closing = text.contains("debito") && v.signum() > 0 ? v.negate() : v;
            b.state = State.DONE;
          }
        }
      }
      case DONE -> {
        // nothing more for this section
      }
    }
  }

  private static List<Line> lines(List<Item> items) {
    List<Line> out = new ArrayList<>();
    Line current = null;
    for (Item i : items) {
      if (current == null || current.page() != i.page() || i.y() - current.y() > SAME_LINE) {
        current = new Line(i.page(), i.y(), new ArrayList<>());
        out.add(current);
      }
      current.items().add(i);
    }
    out.forEach(l -> l.items().sort(java.util.Comparator.comparing(Item::x0)));
    return out;
  }

  /** the text starts with the label; a letter not decoded ({@code ?}) stands for any letter */
  static boolean starts(String text, String label) {
    if (text.length() < label.length()) {
      return false;
    }
    for (int i = 0; i < label.length(); i++) {
      char t = text.charAt(i);
      char l = label.charAt(i);
      if (t != l && !(t == IntesaCodes.UNKNOWN && Character.isLetter(l))) {
        return false;
      }
    }
    return true;
  }

  private static LocalDate day(String text) {
    Matcher m = DAY.matcher(text.strip());
    return m.matches() ? date(m) : null;
  }

  private static LocalDate dayIn(String text) {
    Matcher m = DAY_IN.matcher(text);
    return m.find() ? date(m) : null;
  }

  private static LocalDate date(Matcher m) {
    try {
      return LocalDate.parse(m.group(1) + "." + m.group(2) + "." + m.group(3), DMY);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static boolean inColumn(Item i) {
    return isDebit(i) || (i.x1() >= CREDIT_MIN && i.x1() <= CREDIT_MAX);
  }

  private static boolean isDebit(Item i) {
    return i.x1() >= DEBIT_MIN && i.x1() <= DEBIT_MAX;
  }

  /** an amount, or something in its place that cannot be read (an image, digits with a comma) */
  private static boolean amountLike(Item i) {
    if (i.image()) {
      return true;
    }
    String t = clean(i.text());
    return amount(t) != null || (t.chars().anyMatch(Character::isDigit) && t.contains(",") && !t.contains(" "));
  }

  private static String clean(String text) {
    return text.replaceAll("[\\s\\u2007\\u00a0\\u202f]", "");
  }

  /** the amount of a piece, null when it cannot be read */
  static BigDecimal amount(Item i) {
    return amount(clean(i.text()));
  }

  static BigDecimal amount(String cleaned) {
    Matcher m = AMOUNT.matcher(cleaned);
    if (!m.matches()) {
      return null;
    }
    BigDecimal v = new BigDecimal(m.group(2).replaceAll("[.\\x19]", "") + "." + m.group(3));
    return "-".equals(m.group(1)) ? v.negate() : v;
  }

  /** the amount of the column on the line (Totali), null when none or not readable */
  private static BigDecimal column(Line line, float min, float max) {
    for (Item i : line.items()) {
      if (i.x1() >= min && i.x1() <= max && amountLike(i)) {
        return amount(i);
      }
    }
    return null;
  }

  /** the balance on the line: the last amount right of the label; a "-" just before it makes it negative */
  private static BigDecimal balance(Line line) {
    List<Item> items = line.items();
    for (int k = items.size() - 1; k >= 0; k--) {
      Item i = items.get(k);
      if (i.x0() < BALANCE_MIN_X || !amountLike(i)) {
        continue;
      }
      BigDecimal v = amount(i);
      if (v != null && k > 0 && !items.get(k - 1).image() && clean(items.get(k - 1).text()).endsWith("-")) {
        v = v.negate();
      }
      return v;
    }
    return null;
  }

  private static String descriptionOf(Line line) {
    StringBuilder b = new StringBuilder();
    for (Item i : line.items()) {
      if (!i.image() && i.x0() >= DESCRIPTION_MIN_X && i.x0() < DESCRIPTION_MAX_X && !inColumn(i)) {
        b.append(b.isEmpty() ? "" : " ").append(i.text());
      }
    }
    return b.toString().replace("\u0019", "").replaceAll("[\\s\\u2007\\u00a0]+", " ").strip();
  }

  private static String description(List<String> lines) {
    String d = String.join(" ", lines).replaceAll("\\s+", " ").strip();
    return d.length() > MAX_DESCRIPTION ? d.substring(0, MAX_DESCRIPTION) : d;
  }
}
