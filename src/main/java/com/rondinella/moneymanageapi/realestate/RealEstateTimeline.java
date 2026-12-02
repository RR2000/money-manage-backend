package com.rondinella.moneymanageapi.realestate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The value of a property over time. Pure arithmetic, no database: built from the property, its valuations, its OMI
 * quotes, its changes and the user's own factors.
 *
 * <p><b>Estimate</b> (an estimate, not an appraisal): surface (m2) x OMI base (EUR/m2, the middle of the band) x the
 * product of the merit coefficients ({@link RealEstateCoefficients}). The range is the same with the minimum and the
 * maximum of the band. On a day it uses the characteristics in effect that day (the changes up to that day, one on top
 * of the other; the surface falls back to the cadastral surface) and the quote of the latest semester that started on
 * or before that day. Without a surface or a quote there is no estimate.
 *
 * <p><b>Value on a day</b>: a step function, never interpolated. The points are:
 * <ul>
 *   <li>PURCHASE: the purchase price on the purchase date;</li>
 *   <li>MANUAL and MIGRATED: the user's valuations (and the value before the timeline existed) on their day;</li>
 *   <li>ESTIMATE: the estimate on every day something it depends on changes: a change, the start of a semester with a
 *   quote, the purchase date.</li>
 * </ul>
 * On one day a valuation wins over the purchase price, which wins over the estimate. The value of a day is the latest
 * point on or before it; before the first point, the first point (so a property without a purchase date counts on every
 * day, as before). Before the purchase date a property is worth nothing to its owner and does not count.
 */
public final class RealEstateTimeline {

  public static final String PURCHASE = "PURCHASE";
  public static final String ESTIMATE = "ESTIMATE";
  static final BigDecimal HUNDRED = new BigDecimal("100");
  private static final MathContext MC = MathContext.DECIMAL64;

  /** what the property is like on a day; null: not known. {@code extras} null: never said. */
  public record Characteristics(BigDecimal surfaceM2, String energyClass, String condition, String floorLift,
                                String exposure, String building, List<String> extras) {
  }

  /** one factor of an estimate: the coefficient, the option (null: not set) and the factor; {@code own}: the user's */
  public record Factor(String coefficient, String option, BigDecimal factor, boolean own) {
  }

  /** the breakdown of an estimate: base x surface x factors = value; low and high from the OMI band */
  public record Estimate(BigDecimal surfaceM2, Integer year, Integer half, String zone, BigDecimal minPerM2,
                         BigDecimal maxPerM2, BigDecimal basePerM2, List<Factor> factors, BigDecimal product,
                         BigDecimal value, BigDecimal low, BigDecimal high) {
  }

  /** a step of the value: from {@code date} on, {@code value}; {@code kind}: PURCHASE, MANUAL, MIGRATED, ESTIMATE */
  public record Point(LocalDate date, BigDecimal value, String kind) {
  }

  private final RealEstate estate;
  private final List<RealEstateChange> changes;
  private final NavigableMap<LocalDate, RealEstateOmiQuote> quotes = new TreeMap<>();
  private final Map<String, BigDecimal> own;
  private final List<Point> points;

  /**
   * @param own the user's own factors, by {@link #key(String, String)}
   */
  public RealEstateTimeline(RealEstate estate, List<RealEstateValuation> valuations, List<RealEstateOmiQuote> quotes,
                            List<RealEstateChange> changes, Map<String, BigDecimal> own) {
    this.estate = estate;
    this.changes = changes.stream().sorted(Comparator.comparing(RealEstateChange::getEffectiveOn)).toList();
    for (RealEstateOmiQuote q : quotes) {
      this.quotes.put(q.start(), q);
    }
    this.own = Map.copyOf(own);
    this.points = buildPoints(valuations);
  }

  public static String key(String coefficient, String option) {
    return coefficient + ":" + option;
  }

  /** the steps of the value, oldest first, one per day */
  public List<Point> points() {
    return points;
  }

  /** the value of the whole property on a day; null when it does not count that day */
  public BigDecimal valueOn(LocalDate day) {
    Point p = pointOn(day);
    return p == null ? null : p.value();
  }

  /** the point in effect on a day (before the first one: the first one); null when it does not count that day */
  public Point pointOn(LocalDate day) {
    if (points.isEmpty() || (estate.getPurchaseDate() != null && day.isBefore(estate.getPurchaseDate()))) {
      return null;
    }
    Point found = points.getFirst();
    for (Point p : points) {
      if (p.date().isAfter(day)) {
        break;
      }
      found = p;
    }
    return found;
  }

  /** the value on a day times the share the user owns (all of it when not said); null when it does not count */
  public BigDecimal ownedValueOn(LocalDate day) {
    BigDecimal value = valueOn(day);
    return value == null ? null : owned(value, estate.getOwnershipPercent());
  }

  public static BigDecimal owned(BigDecimal value, BigDecimal percent) {
    if (percent == null || percent.compareTo(HUNDRED) == 0) {
      return value;
    }
    return value.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
  }

  /** the characteristics in effect on a day (the changes up to and including that day) */
  public Characteristics characteristicsOn(LocalDate day) {
    return fold(day, true);
  }

  /** the characteristics just before a day (the changes before it) */
  public Characteristics characteristicsBefore(LocalDate day) {
    return fold(day, false);
  }

  /** the quote of the latest semester that started on or before a day, or null */
  public RealEstateOmiQuote quoteOn(LocalDate day) {
    Map.Entry<LocalDate, RealEstateOmiQuote> e = quotes.floorEntry(day);
    return e == null ? null : e.getValue();
  }

  /** the estimate on a day, or null without a surface or a quote */
  public Estimate estimateOn(LocalDate day) {
    return estimate(characteristicsOn(day), quoteOn(day), own);
  }

  /**
   * What a change added to the estimate on its day: the estimate with it minus the estimate without it, with the
   * same quote. Null when there is no estimate on that day, and for the first change: it says what the property is
   * like from the start, there is nothing before it to compare with.
   */
  public BigDecimal gainOf(RealEstateChange change) {
    LocalDate day = change.getEffectiveOn();
    if (changes.isEmpty() || !changes.getFirst().getEffectiveOn().isBefore(day)) {
      return null;
    }
    RealEstateOmiQuote quote = quoteOn(day);
    Estimate after = estimate(characteristicsOn(day), quote, own);
    Estimate before = estimate(characteristicsBefore(day), quote, own);
    return after == null || before == null ? null : after.value().subtract(before.value());
  }

  /**
   * The estimate of a property with these characteristics and this quote: null without a surface or a quote.
   * Options not set count 1.
   */
  public static Estimate estimate(Characteristics c, RealEstateOmiQuote quote, Map<String, BigDecimal> own) {
    if (c == null || quote == null || c.surfaceM2() == null) {
      return null;
    }
    List<Factor> factors = new ArrayList<>();
    factors.add(factor(RealEstateCoefficients.ENERGY, c.energyClass(), own));
    factors.add(factor(RealEstateCoefficients.CONDITION, c.condition(), own));
    factors.add(factor(RealEstateCoefficients.FLOOR, c.floorLift(), own));
    factors.add(factor(RealEstateCoefficients.EXPOSURE, c.exposure(), own));
    factors.add(factor(RealEstateCoefficients.BUILDING, c.building(), own));
    if (c.extras() == null || c.extras().isEmpty()) {
      factors.add(factor(RealEstateCoefficients.EXTRAS, null, own));
    } else {
      for (String extra : c.extras()) {
        factors.add(factor(RealEstateCoefficients.EXTRAS, extra, own));
      }
    }
    BigDecimal product = BigDecimal.ONE;
    for (Factor f : factors) {
      product = product.multiply(f.factor(), MC);
    }
    BigDecimal base = quote.getMinPerM2().add(quote.getMaxPerM2()).divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP);
    BigDecimal surface = c.surfaceM2();
    return new Estimate(surface, quote.getYear(), quote.getHalf(), quote.getZone(), quote.getMinPerM2(),
        quote.getMaxPerM2(), base, factors, product.setScale(6, RoundingMode.HALF_UP),
        euros(surface.multiply(base, MC).multiply(product, MC)),
        euros(surface.multiply(quote.getMinPerM2(), MC).multiply(product, MC)),
        euros(surface.multiply(quote.getMaxPerM2(), MC).multiply(product, MC)));
  }

  /** "A,B" to [A, B]; "" to []; null to null */
  public static List<String> extras(String extras) {
    if (extras == null) {
      return null;
    }
    return Arrays.stream(extras.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
  }

  private static Factor factor(String coefficient, String option, Map<String, BigDecimal> own) {
    if (option == null) {
      return new Factor(coefficient, null, BigDecimal.ONE, false);
    }
    BigDecimal mine = own.get(key(coefficient, option));
    if (mine != null) {
      return new Factor(coefficient, option, mine, true);
    }
    BigDecimal standard = RealEstateCoefficients.factor(coefficient, option);
    return new Factor(coefficient, option, standard == null ? BigDecimal.ONE : standard, false);
  }

  /** whole euros, with two decimals like every amount */
  private static BigDecimal euros(BigDecimal value) {
    return value.setScale(0, RoundingMode.HALF_UP).setScale(2, RoundingMode.UNNECESSARY);
  }

  private Characteristics fold(LocalDate day, boolean inclusive) {
    BigDecimal surface = estate.getCadastralSurfaceM2();
    String energy = null;
    String condition = null;
    String floorLift = null;
    String exposure = null;
    String building = null;
    List<String> extras = null;
    for (RealEstateChange c : changes) {
      if (c.getEffectiveOn().isAfter(day) || (!inclusive && c.getEffectiveOn().equals(day))) {
        break;
      }
      if (c.getSurfaceM2() != null) surface = c.getSurfaceM2();
      if (c.getEnergyClass() != null) energy = c.getEnergyClass();
      if (c.getCondition() != null) condition = c.getCondition();
      if (c.getFloorLift() != null) floorLift = c.getFloorLift();
      if (c.getExposure() != null) exposure = c.getExposure();
      if (c.getBuilding() != null) building = c.getBuilding();
      if (c.getExtras() != null) extras = extras(c.getExtras());
    }
    return new Characteristics(surface, energy, condition, floorLift, exposure, building, extras);
  }

  /** one point per day: the valuation, else the purchase, else the estimate */
  private List<Point> buildPoints(List<RealEstateValuation> valuations) {
    NavigableMap<LocalDate, Point> byDay = new TreeMap<>();
    TreeSet<LocalDate> days = new TreeSet<>(quotes.keySet());
    changes.forEach(c -> days.add(c.getEffectiveOn()));
    if (estate.getPurchaseDate() != null) {
      days.add(estate.getPurchaseDate());
    }
    for (LocalDate day : days) {
      Estimate e = estimateOn(day);
      if (e != null) {
        byDay.put(day, new Point(day, e.value(), ESTIMATE));
      }
    }
    if (estate.getPurchaseDate() != null && estate.getPurchasePrice() != null) {
      byDay.put(estate.getPurchaseDate(), new Point(estate.getPurchaseDate(), estate.getPurchasePrice(), PURCHASE));
    }
    for (RealEstateValuation v : valuations) {
      byDay.put(v.getValuedOn(), new Point(v.getValuedOn(), v.getValue(), v.getSource()));
    }
    return List.copyOf(byDay.values());
  }
}
