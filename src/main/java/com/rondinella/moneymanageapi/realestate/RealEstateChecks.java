package com.rondinella.moneymanageapi.realestate;

import com.rondinella.moneymanageapi.assets.Checks;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The rules of the cadastral data, the OMI quotes and the characteristics. A broken rule is a 400 with a code:
 * TEXT_TOO_LONG, MUNICIPALITY_CODE (a letter and three digits, e.g. H501), CADASTRAL_ID (sheet, parcel, subunit:
 * letters and digits, at most 10; class at most 5), CADASTRAL_CATEGORY (e.g. A/3), ROOMS_RANGE (0 to 999.5 in halves),
 * SURFACE_RANGE (above 0, at most 100000 m2, two decimals), SHARE_RANGE (above 0, at most 100, three decimals),
 * YEAR_RANGE (1000 to this year), OPTION (not an option of the coefficient), FACTOR_RANGE (0.5 to 1.5, three
 * decimals), OMI_RANGE (above 0, max not below min, at most 100000 EUR/m2, two decimals), SEMESTER (half 1 or 2, from
 * 1990, started already).
 */
final class RealEstateChecks {

  static final BigDecimal MAX_SURFACE = new BigDecimal("100000");
  static final BigDecimal MAX_ROOMS = new BigDecimal("999.5");
  static final BigDecimal MAX_PER_M2 = new BigDecimal("100000");
  private static final Pattern MUNICIPALITY_CODE = Pattern.compile("[A-Z][0-9]{3}");
  private static final Pattern ID = Pattern.compile("[A-Z0-9]{1,10}");
  private static final Pattern CLASS = Pattern.compile("[A-Z0-9]{1,5}");
  private static final Pattern CATEGORY = Pattern.compile("[A-F]/[0-9]{1,2}");

  private RealEstateChecks() {
  }

  /** optional text of at most {@code max} characters, trimmed, null when empty */
  static String text(String text, int max) {
    String clean = Checks.text(text);
    if (clean != null && clean.length() > max) {
      throw Checks.bad("TEXT_TOO_LONG");
    }
    return clean;
  }

  static String municipalityCode(String code) {
    return matching(code, MUNICIPALITY_CODE, "MUNICIPALITY_CODE");
  }

  static String cadastralId(String id) {
    return matching(id, ID, "CADASTRAL_ID");
  }

  static String cadastralClass(String value) {
    return matching(value, CLASS, "CADASTRAL_ID");
  }

  static String category(String category) {
    return matching(category == null ? null : category.replace(" ", ""), CATEGORY, "CADASTRAL_CATEGORY");
  }

  static BigDecimal rooms(BigDecimal rooms) {
    if (rooms == null) {
      return null;
    }
    if (rooms.signum() < 0 || rooms.compareTo(MAX_ROOMS) > 0
        || rooms.multiply(BigDecimal.TWO).stripTrailingZeros().scale() > 0) {
      throw Checks.bad("ROOMS_RANGE");
    }
    return rooms;
  }

  static BigDecimal surface(BigDecimal surface) {
    if (surface == null) {
      return null;
    }
    if (surface.signum() <= 0 || surface.compareTo(MAX_SURFACE) > 0 || surface.stripTrailingZeros().scale() > 2) {
      throw Checks.bad("SURFACE_RANGE");
    }
    return surface;
  }

  static BigDecimal share(BigDecimal percent) {
    if (percent == null) {
      return null;
    }
    if (percent.signum() <= 0 || percent.compareTo(RealEstateTimeline.HUNDRED) > 0
        || percent.stripTrailingZeros().scale() > 3) {
      throw Checks.bad("SHARE_RANGE");
    }
    return percent;
  }

  static Integer year(Integer year, LocalDate today) {
    if (year != null && (year < 1000 || year > today.getYear())) {
      throw Checks.bad("YEAR_RANGE");
    }
    return year;
  }

  /** an option of a single-choice coefficient, or null */
  static String option(String coefficient, String option) {
    if (option == null || option.isBlank()) {
      return null;
    }
    String code = option.strip().toUpperCase(Locale.ROOT);
    if (!RealEstateCoefficients.exists(coefficient, code)) {
      throw Checks.bad("OPTION");
    }
    return code;
  }

  /** the extras as stored: null (not said), "" (none) or "A,B" (each once, in the order given) */
  static String extras(List<String> extras) {
    if (extras == null) {
      return null;
    }
    LinkedHashSet<String> codes = new LinkedHashSet<>();
    for (String extra : extras) {
      String code = option(RealEstateCoefficients.EXTRAS, extra);
      if (code != null) {
        codes.add(code);
      }
    }
    return String.join(",", new ArrayList<>(codes));
  }

  static BigDecimal factor(BigDecimal factor) {
    if (factor == null || factor.compareTo(RealEstateCoefficients.MIN_FACTOR) < 0
        || factor.compareTo(RealEstateCoefficients.MAX_FACTOR) > 0 || factor.stripTrailingZeros().scale() > 3) {
      throw Checks.bad("FACTOR_RANGE");
    }
    return factor;
  }

  static void quote(BigDecimal min, BigDecimal max) {
    for (BigDecimal v : new BigDecimal[] {min, max}) {
      if (v == null || v.signum() <= 0 || v.compareTo(MAX_PER_M2) > 0 || v.stripTrailingZeros().scale() > 2) {
        throw Checks.bad("OMI_RANGE");
      }
    }
    if (max.compareTo(min) < 0) {
      throw Checks.bad("OMI_RANGE");
    }
  }

  static void semester(int year, int half, LocalDate today) {
    if ((half != 1 && half != 2) || year < 1990 || RealEstateOmiQuote.start(Math.min(year, 9999), half).isAfter(today)) {
      throw Checks.bad("SEMESTER");
    }
  }

  private static String matching(String value, Pattern pattern, String code) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String clean = value.strip().toUpperCase(Locale.ROOT);
    if (!pattern.matcher(clean).matches()) {
      throw Checks.bad(code);
    }
    return clean;
  }
}
