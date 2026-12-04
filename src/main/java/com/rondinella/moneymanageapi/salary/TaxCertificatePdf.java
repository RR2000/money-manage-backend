package com.rondinella.moneymanageapi.salary;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Italian yearly certificate of an employer (Certificazione Unica, CU), read by its numbered boxes: the employment
 * income (boxes 1 and 2), the income tax and the regional and municipal taxes withheld (21, 22, 26, 27, 29) and, in the
 * social security part, the taxable pay and the employee's contributions (4 and 6). Who the employee is is never read.
 */
public final class TaxCertificatePdf {

  /** what a certificate says for its year; null: the box is empty */
  public record Certificate(int year, BigDecimal income, BigDecimal incomeTax, BigDecimal regionalTax,
                            BigDecimal municipalAdvance, BigDecimal municipalBalance,
                            BigDecimal municipalNextAdvance, BigDecimal socialTaxable, BigDecimal socialEmployee) {

    /** the municipal tax withheld in the year: this year's advance and last year's balance */
    public BigDecimal municipalTax() {
      return add(municipalAdvance, municipalBalance);
    }
  }

  private static final Pattern YEAR = Pattern.compile("ALL'ANNO(\\d{4})");
  private static final Pattern AMOUNT = Pattern.compile("\\d{1,3}(\\.\\d{3})*,\\d{2}");
  /** how far below its number a box's amount is */
  private static final float BELOW = 6;

  private TaxCertificatePdf() {
  }

  /** the title of the employment part of the certificate */
  public static final String TITLE = "CERTIFICAZIONE LAVORO DIPENDENTE";

  public static boolean is(IntesaPdf.Pages pages) {
    return pages.items().stream().anyMatch(i -> i.text().contains(TITLE));
  }

  /** whether a text (the plain text of the pages) has the title of a certificate */
  public static boolean is(String text) {
    return text != null && text.contains(TITLE);
  }

  public static Certificate read(byte[] pdf) throws IOException {
    return read(IntesaPdf.read(pdf));
  }

  public static Certificate read(IntesaPdf.Pages pages) {
    if (!is(pages)) {
      throw new IllegalArgumentException("NOT_A_CERTIFICATE");
    }
    List<IntesaPdf.Item> items = pages.items();
    Integer year = null;
    for (List<IntesaPdf.Item> row : PayslipPdf.rows(items)) {
      String text = String.join("", row.stream().map(IntesaPdf.Item::text).toList()).replaceAll("\\s", "");
      Matcher m = YEAR.matcher(text);
      if (m.find()) {
        year = Integer.parseInt(m.group(1));
        break;
      }
    }
    if (year == null) {
      throw new IllegalArgumentException("CERTIFICATE_YEAR");
    }
    IntesaPdf.Item fiscal = first(items, "DATI FISCALI").orElseThrow(() -> new IllegalArgumentException("CERTIFICATE_BOXES"));
    Optional<IntesaPdf.Item> social = first(items, "DATI PREVIDENZIALI");
    BigDecimal income = add(box(items, fiscal, "1"), box(items, fiscal, "2"));
    return new Certificate(year, income, box(items, fiscal, "21"), box(items, fiscal, "22"),
        box(items, fiscal, "26"), box(items, fiscal, "27"), box(items, fiscal, "29"),
        social.map(s -> box(items, s, "4")).orElse(null), social.map(s -> box(items, s, "6")).orElse(null));
  }

  private static Optional<IntesaPdf.Item> first(List<IntesaPdf.Item> items, String text) {
    return items.stream().filter(i -> i.text().strip().equals(text))
        .min(Comparator.comparingInt(IntesaPdf.Item::page).thenComparing(IntesaPdf.Item::y));
  }

  /**
   * The amount of the box numbered {@code number}: the first such number on the page of {@code from} below it, the
   * amount just under it from its left edge to the next number of its row; null: empty.
   */
  static BigDecimal box(List<IntesaPdf.Item> items, IntesaPdf.Item from, String number) {
    IntesaPdf.Item label = items.stream()
        .filter(i -> i.page() == from.page() && i.y() > from.y() && i.text().strip().equals(number))
        .min(Comparator.comparing(IntesaPdf.Item::y)).orElse(null);
    if (label == null) {
      return null;
    }
    float next = items.stream()
        .filter(i -> i.page() == label.page() && Math.abs(i.y() - label.y()) < 1.5f && i.x0() > label.x0()
            && i.text().strip().matches("\\d{1,3}"))
        .map(IntesaPdf.Item::x0).min(Float::compare).orElse(Float.MAX_VALUE);
    return items.stream()
        .filter(i -> i.page() == label.page() && i.y() > label.y() && i.y() - label.y() <= BELOW
            && i.x0() >= label.x0() - 2 && i.x0() < next && AMOUNT.matcher(i.text().strip()).matches())
        .min(Comparator.comparing(IntesaPdf.Item::x0))
        .map(i -> PayslipPdf.number(i.text().strip())).orElse(null);
  }

  static BigDecimal add(BigDecimal a, BigDecimal b) {
    if (a == null) {
      return b;
    }
    return b == null ? a : a.add(b);
  }
}
