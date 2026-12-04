package com.rondinella.moneymanageapi.banktransactions;

import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvValidationException;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Revolut account statement (CSV export) merged into an account that is already there (e.g. synced from the bank):
 * which rows of the file are already movements of the account, which are missing, which cannot be told. Pure: the rows
 * of the file and of the account in, a plan out; nothing is read or written here.
 * <p>
 * A row of the file and a movement are the same when they have the same currency and the same amount (or the amount
 * less the fee), are at most {@link #DAYS} calendar days apart (from the started or the completed day of the row), and each is
 * the other's best candidate by description (words in common). A row with no candidate is missing; one whose best
 * candidates tie, or whose best candidate is taken by another row, is left out for a look by hand. Only COMPLETED rows
 * of the chosen product count; the others (reverted, declined, pending, other products) are only counted.
 */
public final class RevolutMerge {

  public static final int DAYS = 2;
  /** the product of the rows of a savings statement (it has no section title) */
  public static final String SAVINGS_PRODUCT = "Instant Access Savings (EUR)";
  /** the column that tells the plain export */
  public static final String STARTED = "Started Date";
  /** the columns the plain export must have */
  public static final List<String> PLAIN_COLUMNS = List.of("Product", STARTED, "Description", "Amount", "Currency",
      "State");
  /** the column that tells a savings statement (it has no section title) */
  public static final String SAVINGS_HEADER = "Gross Interest Rate Earned";
  private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

  /** a row of the statement; {@code balance}: of the product after the row, null when the file has none */
  public record Row(int line, String type, String product, LocalDateTime started, LocalDateTime completed,
                    String description, BigDecimal amount, BigDecimal fee, String currency, String state,
                    BigDecimal balance) {
  }

  /** a movement of the account */
  public record Existing(long id, LocalDateTime datetime, String description, BigDecimal amount, String currency) {
  }

  /** {@code skipped}: rows not completed or of another product, by reason ("REVERTED", "product Savings"...) */
  public record Plan(List<Row> fresh, Map<Row, Long> matched, List<Row> ambiguous, Map<String, Integer> skipped) {
  }

  private RevolutMerge() {
  }

  /**
   * The rows of the file: the plain export (one table, columns Product, Started Date, Completed Date, State...), or
   * the savings statement of a savings account (no title; "Date, Description, Gross Interest Rate Earned, Money in,
   * Money out, Balance", the header maybe twice, amounts like "€11,500.00" or, read with the wrong encoding,
   * "â‚¬11,500.00"): product {@link #SAVINGS_PRODUCT}; or
   * the consolidated statement with sections (a title such as "Personal Account (EUR)" or "Bills (EUR)", then
   * "Date, Description, Category, Money in/out, Balance, ..., Fees"; the interest of a savings account: "Date,
   * Description, Gross rate, ..., Net interest", with days as 7/9/25): there each section is a product named by its
   * title, in the currency of the title, every row completed, at noon of its day.
   */
  public static List<Row> parse(String csv) throws IOException, CsvValidationException {
    List<String[]> lines = new ArrayList<>();
    try (CSVReader reader = new CSVReader(new StringReader(csv))) {
      String[] line;
      while ((line = reader.readNext()) != null) {
        lines.add(line);
      }
    }
    if (lines.isEmpty()) {
      return List.of();
    }
    boolean plain = Arrays.stream(lines.getFirst()).anyMatch(h -> h.strip().replace("﻿", "").equals(STARTED));
    // the header line of a savings statement: "Date" with the BOM, or read with the wrong encoding ("ï»¿Date")
    for (String[] l : lines) {
      if (l.length > 0) {
        l[0] = l[0].replace("﻿", "").replace("ï»¿", "");
      }
    }
    return plain ? plain(csv) : sections(lines);
  }

  private static final Pattern TITLE_CURRENCY = Pattern.compile("\\(([A-Z]{3})\\)\\s*$");
  private static final DateTimeFormatter STATEMENT_DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);
  /** the interest of the savings accounts: 7/9/25 */
  private static final DateTimeFormatter INTEREST_DAY = DateTimeFormatter.ofPattern("M/d/yy", Locale.ENGLISH);

  private static List<Row> sections(List<String[]> lines) {
    List<Row> rows = new ArrayList<>();
    String title = null;
    String currency = null;
    String[] header = null;
    for (int i = 0; i < lines.size(); i++) {
      String[] r = lines.get(i);
      String first = r.length == 0 ? "" : r[0].strip().replace("﻿", "");
      long filled = Arrays.stream(r).filter(c -> !c.isBlank()).count();
      if (first.isEmpty() || first.startsWith("---")) {
        continue;
      }
      if (first.equals("Date")) {
        header = r;
        // a savings statement has no section title: its product, in euro
        if (title == null && Arrays.stream(r).anyMatch(h -> h.strip().equals(SAVINGS_HEADER))) {
          title = SAVINGS_PRODUCT;
          currency = "EUR";
        }
        continue;
      }
      LocalDate day = statementDay(first);
      if (day == null) {
        if (filled == 1 && !first.equals("Total") && !first.startsWith("Transaction statement")) {
          // a section: its title, and the currency in it
          Matcher m = TITLE_CURRENCY.matcher(first);
          title = first.replaceAll("\\s+", " ");
          currency = m.find() ? m.group(1) : null;
          header = null;
        }
        continue;
      }
      if (header == null || title == null || currency == null) {
        continue;
      }
      // the interest of a savings account has no "Money in/out": its net interest is the movement
      String amount = column(r, header, "Money in/out", currency);
      if (amount == null) {
        amount = column(r, header, "Net interest", currency);
      }
      if (amount == null) {
        // the savings statement: money in and money out apart
        String in = column(r, header, "Money in", currency);
        String outText = column(r, header, "Money out", currency);
        boolean hasIn = in != null && !in.isBlank();
        boolean hasOut = outText != null && !outText.isBlank();
        if (hasIn || hasOut) {
          amount = (hasIn ? money(in) : BigDecimal.ZERO).subtract(hasOut ? money(outText).abs() : BigDecimal.ZERO)
              .toPlainString();
        }
      }
      String fee = column(r, header, "Fees", currency);
      if (amount == null) {
        continue;
      }
      String description = column(r, header, "Description", null);
      String category = column(r, header, "Category", null);
      LocalDateTime at = day.atTime(12, 0);
      String balance = column(r, header, "Balance", currency);
      rows.add(new Row(i + 1, category == null ? "" : category, title, at, at, description == null ? "" : description,
          money(amount), fee == null ? BigDecimal.ZERO : money(fee), currency, "COMPLETED",
          balance == null || balance.isBlank() ? null : money(balance)));
    }
    return rows;
  }

  private static LocalDate statementDay(String text) {
    for (DateTimeFormatter f : List.of(STATEMENT_DAY, INTEREST_DAY)) {
      try {
        return LocalDate.parse(text, f);
      } catch (DateTimeParseException e) {
        // the next format
      }
    }
    return null;
  }

  /** the value of a column; when the name is there twice (an amount in two currencies), the one in {@code currency} */
  private static String column(String[] r, String[] header, String name, String currency) {
    String any = null;
    for (int c = 0; c < header.length && c < r.length; c++) {
      if (!header[c].strip().equals(name)) {
        continue;
      }
      String v = r[c].strip();
      if (any == null) {
        any = v;
      }
      if (currency != null && (v.contains(currency) || ("EUR".equals(currency) && (v.contains("€") || v.contains("â‚¬"))))) {
        return v;
      }
    }
    return any;
  }

  /** "-€1,234.56", "1,000.00 NOK", "€0.00": the number, with its sign */
  static BigDecimal money(String text) {
    String t = text.strip();
    boolean negative = t.startsWith("-");
    String digits = t.replaceAll("[^0-9.]", "");
    if (digits.isEmpty()) {
      return BigDecimal.ZERO;
    }
    BigDecimal v = new BigDecimal(digits);
    return negative ? v.negate() : v;
  }

  /** the plain export: one table with Product, Started Date, Completed Date, State */
  private static List<Row> plain(String csv) throws IOException, CsvValidationException {
    List<Row> rows = new ArrayList<>();
    try (CSVReader reader = new CSVReader(new StringReader(csv))) {
      String[] headers = reader.readNext();
      if (headers == null) {
        return rows;
      }
      Map<String, Integer> col = new HashMap<>();
      for (int i = 0; i < headers.length; i++) {
        col.put(headers[i].strip().replace("﻿", ""), i);
      }
      for (String needed : PLAIN_COLUMNS) {
        if (!col.containsKey(needed)) {
          throw new IllegalArgumentException("not a Revolut statement: no column " + needed);
        }
      }
      String[] data;
      int line = 1;
      while ((data = reader.readNext()) != null) {
        line++;
        if (data.length == 1 && data[0].isBlank()) {
          continue;
        }
        rows.add(new Row(line, get(data, col, "Type"), get(data, col, "Product"), when(get(data, col, "Started Date")),
            when(get(data, col, "Completed Date")), get(data, col, "Description"), number(get(data, col, "Amount")),
            number(get(data, col, "Fee")), get(data, col, "Currency"), get(data, col, "State"),
            get(data, col, "Balance").isBlank() ? null : number(get(data, col, "Balance"))));
      }
    }
    return rows;
  }

  private static String get(String[] data, Map<String, Integer> col, String name) {
    Integer i = col.get(name);
    return i == null || i >= data.length ? "" : data[i].strip();
  }

  private static LocalDateTime when(String text) {
    return text == null || text.isBlank() ? null : LocalDateTime.parse(text, WHEN);
  }

  private static BigDecimal number(String text) {
    return text == null || text.isBlank() ? BigDecimal.ZERO : new BigDecimal(text);
  }

  /** the plan for the rows of {@code product} against the movements of the account */
  public static Plan plan(List<Row> rows, List<Existing> existing, String product) {
    Map<String, Integer> skipped = new HashMap<>();
    List<Row> wanted = new ArrayList<>();
    for (Row r : rows) {
      if (!product.equalsIgnoreCase(r.product())) {
        skipped.merge("product " + r.product(), 1, Integer::sum);
      } else if (!"COMPLETED".equalsIgnoreCase(r.state())) {
        skipped.merge(r.state().toUpperCase(Locale.ROOT), 1, Integer::sum);
      } else if (r.amount().signum() == 0 && r.fee().signum() == 0) {
        skipped.merge("zero", 1, Integer::sum);
      } else {
        wanted.add(r);
      }
    }
    // identical rows (same day, amount and text) and identical movements pair off one by one, in order: a statement
    // imported again finds each of them, however many equal ones a day has
    Map<Row, Long> matched = new HashMap<>();
    Set<Long> taken = new HashSet<>();
    Map<List<String>, java.util.ArrayDeque<Existing>> exact = new HashMap<>();
    for (Existing e : existing) {
      exact.computeIfAbsent(key(e.datetime().toLocalDate(), e.amount(), e.description()),
          k -> new java.util.ArrayDeque<>()).add(e);
    }
    List<Row> rest = new ArrayList<>();
    for (Row r : wanted) {
      java.util.ArrayDeque<Existing> equal = exact.get(key(dayOf(r).toLocalDate(), r.amount(), r.description()));
      Existing e = equal == null ? null : equal.poll();
      if (e != null) {
        matched.put(r, e.id());
        taken.add(e.id());
      } else {
        rest.add(r);
      }
    }
    // for each row its candidates with their score; for each movement the rows that want it
    Map<Row, List<long[]>> scored = new HashMap<>();
    Map<Long, Integer> bestFor = new HashMap<>();
    Map<Long, Integer> bestCount = new HashMap<>();
    for (Row r : rest) {
      List<long[]> list = new ArrayList<>();
      for (Existing e : existing) {
        if (!taken.contains(e.id()) && same(r, e)) {
          int s = score(r.description(), e.description()) * 10 + (DAYS - days(r, e));
          list.add(new long[] {e.id(), s});
          int prev = bestFor.getOrDefault(e.id(), -1);
          if (s > prev) {
            bestFor.put(e.id(), s);
            bestCount.put(e.id(), 1);
          } else if (s == prev) {
            bestCount.merge(e.id(), 1, Integer::sum);
          }
        }
      }
      scored.put(r, list);
    }
    List<Row> fresh = new ArrayList<>();
    List<Row> ambiguous = new ArrayList<>();
    for (Row r : wanted) {
      if (matched.containsKey(r)) {
        continue;
      }
      List<long[]> list = scored.get(r);
      if (list.isEmpty()) {
        fresh.add(r);
        continue;
      }
      long best = list.stream().mapToLong(x -> x[1]).max().orElse(0);
      List<long[]> top = list.stream().filter(x -> x[1] == best).toList();
      long id = top.getFirst()[0];
      // one best candidate, which has this row as its only best row, and is not taken yet
      if (top.size() == 1 && bestFor.get(id) == best && bestCount.get(id) == 1 && taken.add(id)) {
        matched.put(r, id);
      } else {
        ambiguous.add(r);
      }
    }
    return new Plan(fresh, matched, ambiguous, skipped);
  }

  /** day, amount and text of a row or a movement, for the identical ones */
  private static List<String> key(LocalDate day, BigDecimal amount, String description) {
    return List.of(String.valueOf(day), amount == null ? "" : amount.stripTrailingZeros().toPlainString(),
        description == null ? "" : description.strip());
  }

  /** the moment of a row as a movement: when it was completed, else when it started */
  public static LocalDateTime dayOf(Row r) {
    return r.completed() != null ? r.completed() : r.started();
  }

  private static boolean same(Row r, Existing e) {
    if (r.currency() == null || e.currency() == null || !r.currency().equalsIgnoreCase(e.currency())) {
      return false;
    }
    boolean amount = r.amount().compareTo(e.amount()) == 0 || r.amount().subtract(r.fee()).compareTo(e.amount()) == 0;
    if (!amount) {
      return false;
    }
    // the daily interest of a savings account says the day it is for ("... for Dec 3, 2026"): two such rows are the
    // same only for the same day, however close and equal they are
    String rowFor = forDay(r.description());
    String movementFor = forDay(e.description());
    if (rowFor != null && movementFor != null && !rowFor.equals(movementFor)) {
      return false;
    }
    // calendar days, not hours: the statement with sections has only the day (the row is put at noon), so a movement
    // two days later in the evening is still within reach
    for (LocalDateTime t : Arrays.asList(r.started(), r.completed())) {
      if (t != null && Math.abs(ChronoUnit.DAYS.between(t.toLocalDate(), e.datetime().toLocalDate())) <= DAYS) {
        return true;
      }
    }
    return false;
  }

  private static final Pattern FOR_DAY = Pattern.compile("\\bfor ([A-Z][a-z]{2} \\d{1,2}, \\d{4})\\b");

  /** the day a text says it is for ("Net Interest Paid to 'X' for Dec 3, 2026": "Dec 3, 2026"), else null */
  static String forDay(String text) {
    Matcher m = text == null ? null : FOR_DAY.matcher(text);
    return m != null && m.find() ? m.group(1) : null;
  }

  /** the calendar days between a row and a movement (the closer of its started and completed day) */
  private static int days(Row r, Existing e) {
    int best = Integer.MAX_VALUE;
    for (LocalDateTime t : Arrays.asList(r.started(), r.completed())) {
      if (t != null) {
        best = (int) Math.min(best, Math.abs(ChronoUnit.DAYS.between(t.toLocalDate(), e.datetime().toLocalDate())));
      }
    }
    return Math.min(best, DAYS);
  }

  /** words (3 letters or more) the two descriptions have in common */
  static int score(String a, String b) {
    Set<String> wa = words(a);
    wa.retainAll(words(b));
    return wa.size();
  }

  private static Set<String> words(String text) {
    Set<String> out = new HashSet<>();
    for (String w : (text == null ? "" : text.toLowerCase(Locale.ROOT)).split("[^\\p{L}\\p{N}]+")) {
      if (w.length() >= 3) {
        out.add(w);
      }
    }
    return out;
  }
}
