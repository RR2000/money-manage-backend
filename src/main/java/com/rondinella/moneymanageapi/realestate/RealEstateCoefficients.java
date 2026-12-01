package com.rondinella.moneymanageapi.realestate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The merit coefficients (coefficienti di merito) of the value estimate, as in Italian appraisal practice: the OMI
 * quote is the price of an ordinary home of the zone in normal condition, and each coefficient moves it up or down for
 * what makes this one different. Every option has a default factor; the user can set their own per property (0.5 to
 * 1.5). An option that is not set is 1.
 *
 * <p>The defaults are deliberately modest, inside the ranges used by appraisal tables and market studies:
 * <ul>
 *   <li>ENERGY: the energy class (APE). Reference E = 1, about 2 points per class: A4 1.15 ... G 0.95, so A4 against G
 *   is about +21%. Most of the Italian stock is in F and G, so the zone average sits around E-F; studies of listing and
 *   sale prices put the premium of the best classes over the worst in the 10-25% range.</li>
 *   <li>CONDITION: the state of the home. OMI quotes are for "normal" condition: FAIR = 1; to renovate 0.80 (the cost
 *   of the works comes off), good 1.05, renovated 1.10, new 1.15.</li>
 *   <li>FLOOR: floor and lift. Ground floor 0.90; first-second floor 1 with a lift, 0.97 without; third and above 1.03
 *   with a lift, 0.90 without; top floor 1.05 with a lift, 0.88 without; a detached house 1.</li>
 *   <li>EXPOSURE: exposure and light. Poor (north, dark, closed view) 0.95, average 1, good 1.03, excellent (two or
 *   more sides, south, open view) 1.06.</li>
 *   <li>BUILDING: age and quality of the building. Poor (old, little upkeep) 0.90, below average 0.95, average 1, good
 *   (well kept, or refurbished) 1.05, excellent (recent or high quality) 1.10.</li>
 *   <li>EXTRAS, several at once, each multiplies: garage 1.05, parking space 1.03, cellar 1.02, balcony 1.02, terrace
 *   1.04, garden 1.04. The cadastral surface (DPR 138/98) already counts the balconies, terraces and cellar of the
 *   unit at a reduced weight: tick them only when the surface used leaves them out. A garage is usually a cadastral
 *   unit of its own (C/6), not in the surface.</li>
 * </ul>
 */
public final class RealEstateCoefficients {

  public static final String ENERGY = "ENERGY";
  public static final String CONDITION = "CONDITION";
  public static final String FLOOR = "FLOOR";
  public static final String EXPOSURE = "EXPOSURE";
  public static final String BUILDING = "BUILDING";
  public static final String EXTRAS = "EXTRAS";

  public static final BigDecimal MIN_FACTOR = new BigDecimal("0.5");
  public static final BigDecimal MAX_FACTOR = new BigDecimal("1.5");

  /** one option of a coefficient and its default factor */
  public record Option(String code, BigDecimal factor) {
  }

  /** a coefficient and its options, in the order they are shown; {@code multiple}: more than one option at once */
  public record Coefficient(String code, boolean multiple, List<Option> options) {
  }

  /** every coefficient, in the order of the breakdown */
  public static final List<Coefficient> ALL = List.of(
      new Coefficient(ENERGY, false, options(
          "A4", "1.15", "A3", "1.12", "A2", "1.10", "A1", "1.08", "B", "1.06", "C", "1.04", "D", "1.02", "E", "1.00",
          "F", "0.98", "G", "0.95")),
      new Coefficient(CONDITION, false, options(
          "TO_RENOVATE", "0.80", "FAIR", "1.00", "GOOD", "1.05", "RENOVATED", "1.10", "NEW", "1.15")),
      new Coefficient(FLOOR, false, options(
          "GROUND", "0.90", "LOW_LIFT", "1.00", "LOW_NO_LIFT", "0.97", "HIGH_LIFT", "1.03", "HIGH_NO_LIFT", "0.90",
          "TOP_LIFT", "1.05", "TOP_NO_LIFT", "0.88", "HOUSE", "1.00")),
      new Coefficient(EXPOSURE, false, options(
          "POOR", "0.95", "AVERAGE", "1.00", "GOOD", "1.03", "EXCELLENT", "1.06")),
      new Coefficient(BUILDING, false, options(
          "POOR", "0.90", "BELOW_AVERAGE", "0.95", "AVERAGE", "1.00", "GOOD", "1.05", "EXCELLENT", "1.10")),
      new Coefficient(EXTRAS, true, options(
          "GARAGE", "1.05", "PARKING", "1.03", "CELLAR", "1.02", "BALCONY", "1.02", "TERRACE", "1.04",
          "GARDEN", "1.04")));

  private static final Map<String, Coefficient> BY_CODE = new LinkedHashMap<>();

  static {
    for (Coefficient c : ALL) {
      BY_CODE.put(c.code(), c);
    }
  }

  private RealEstateCoefficients() {
  }

  public static Coefficient get(String coefficient) {
    return BY_CODE.get(coefficient);
  }

  /** the default factor of an option, or null when the coefficient or the option does not exist */
  public static BigDecimal factor(String coefficient, String option) {
    Coefficient c = BY_CODE.get(coefficient);
    if (c == null || option == null) {
      return null;
    }
    for (Option o : c.options()) {
      if (o.code().equals(option)) {
        return o.factor();
      }
    }
    return null;
  }

  public static boolean exists(String coefficient, String option) {
    return factor(coefficient, option) != null;
  }

  private static List<Option> options(String... pairs) {
    Option[] list = new Option[pairs.length / 2];
    for (int i = 0; i < pairs.length; i += 2) {
      list[i / 2] = new Option(pairs[i], new BigDecimal(pairs[i + 1]));
    }
    return List.of(list);
  }
}
