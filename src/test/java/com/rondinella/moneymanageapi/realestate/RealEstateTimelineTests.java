package com.rondinella.moneymanageapi.realestate;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The value of a property over time: the estimate and its breakdown, the steps, which point wins. Made-up data. */
class RealEstateTimelineTests {

  private static final LocalDate BOUGHT = LocalDate.of(2022, 10, 27);

  private static BigDecimal d(String v) {
    return new BigDecimal(v);
  }

  private static void same(String expected, BigDecimal actual) {
    assertNotNull(actual, "expected " + expected);
    assertEquals(0, d(expected).compareTo(actual), expected + " != " + actual);
  }

  private static RealEstate estate(LocalDate bought, String price) {
    RealEstate e = new RealEstate();
    e.setId(1L);
    e.setName("Flat (example)");
    e.setCurrency("EUR");
    e.setPurchaseDate(bought);
    e.setPurchasePrice(price == null ? null : d(price));
    return e;
  }

  private static RealEstateOmiQuote quote(int year, int half, String min, String max) {
    RealEstateOmiQuote q = new RealEstateOmiQuote();
    q.setYear(year);
    q.setHalf(half);
    q.setMinPerM2(d(min));
    q.setMaxPerM2(d(max));
    return q;
  }

  private static RealEstateChange change(LocalDate day, String surface, String energy, String condition) {
    RealEstateChange c = new RealEstateChange();
    c.setEffectiveOn(day);
    c.setSurfaceM2(surface == null ? null : d(surface));
    c.setEnergyClass(energy);
    c.setCondition(condition);
    return c;
  }

  private static RealEstateValuation valuation(LocalDate day, String value, String source) {
    RealEstateValuation v = new RealEstateValuation();
    v.setValuedOn(day);
    v.setValue(d(value));
    v.setSource(source);
    return v;
  }

  @Test
  void theEstimateIsSurfaceTimesTheMiddleOfTheBandTimesTheFactors() {
    var c = new RealEstateTimeline.Characteristics(d("70"), "C", "RENOVATED", "LOW_NO_LIFT", "GOOD", null,
        List.of("CELLAR", "PARKING"));
    var e = RealEstateTimeline.estimate(c, quote(2026, 1, "1000", "1400"), Map.of());
    same("1200", e.basePerM2());
    // C 1.04 x RENOVATED 1.10 x LOW_NO_LIFT 0.97 x GOOD 1.03 x building not set 1 x CELLAR 1.02 x PARKING 1.03
    same("1.200805", e.product());
    // 70 x 1200 x 1.20080...: whole euros
    same("100868", e.value());
    same("84056", e.low());
    same("117679", e.high());
    assertEquals(7, e.factors().size(), "five coefficients and two extras");
    assertNull(e.factors().get(4).option(), "building not set");
    same("1", e.factors().get(4).factor());
  }

  @Test
  void anOwnFactorTakesThePlaceOfTheDefault() {
    var c = new RealEstateTimeline.Characteristics(d("100"), "F", null, null, null, null, null);
    var standard = RealEstateTimeline.estimate(c, quote(2026, 1, "1000", "1000"), Map.of());
    same("98000", standard.value());
    var own = RealEstateTimeline.estimate(c, quote(2026, 1, "1000", "1000"),
        Map.of(RealEstateTimeline.key("ENERGY", "F"), d("0.9")));
    same("90000", own.value());
    assertTrue(own.factors().getFirst().own());
  }

  @Test
  void noEstimateWithoutASurfaceOrAQuote() {
    var noSurface = new RealEstateTimeline.Characteristics(null, "C", null, null, null, null, null);
    assertNull(RealEstateTimeline.estimate(noSurface, quote(2026, 1, "1000", "1200"), Map.of()));
    var c = new RealEstateTimeline.Characteristics(d("50"), null, null, null, null, null, null);
    assertNull(RealEstateTimeline.estimate(c, null, Map.of()));
  }

  @Test
  void theValueStepsAtEveryChangeAndSemesterAndNeverBeforeThePurchase() {
    RealEstate flat = estate(BOUGHT, "50000");
    List<RealEstateOmiQuote> quotes = List.of(quote(2022, 2, "900", "1100"), quote(2023, 1, "950", "1150"),
        quote(2023, 2, "1000", "1200"));
    List<RealEstateChange> changes = List.of(change(BOUGHT, "66", "F", "FAIR"),
        change(LocalDate.of(2023, 9, 8), "70", null, null));
    var t = new RealEstateTimeline(flat, List.of(), quotes, changes, Map.of());

    assertNull(t.valueOn(BOUGHT.minusDays(1)), "not owned yet");
    same("50000", t.valueOn(BOUGHT));
    same("50000", t.valueOn(LocalDate.of(2022, 12, 31)));
    // 2023-1: 66 x 1050 x F 0.98
    same("67914", t.valueOn(LocalDate.of(2023, 1, 1)));
    // 2023-2: 66 x 1100 x 0.98
    same("71148", t.valueOn(LocalDate.of(2023, 9, 7)));
    // the surface becomes 70 on 8 September 2023: 70 x 1100 x 0.98
    same("75460", t.valueOn(LocalDate.of(2023, 9, 8)));
    same("75460", t.valueOn(LocalDate.of(2030, 1, 1)));

    List<String> kinds = new ArrayList<>();
    t.points().forEach(p -> kinds.add(p.date() + " " + p.kind()));
    assertEquals(List.of("2022-10-27 PURCHASE", "2023-01-01 ESTIMATE", "2023-07-01 ESTIMATE",
        "2023-09-08 ESTIMATE"), kinds, "no estimate in 2022-2 before the first change gives a surface");
  }

  @Test
  void aChangeOfTheEnergyClassShowsItsGain() {
    RealEstate flat = estate(BOUGHT, "50000");
    RealEstateChange works = change(LocalDate.of(2025, 3, 1), null, "C", "RENOVATED");
    var t = new RealEstateTimeline(flat, List.of(), List.of(quote(2025, 1, "1000", "1000")),
        List.of(change(BOUGHT, "70", "F", "FAIR"), works), Map.of());
    // before: 70 x 1000 x 0.98 = 68600; after: 70 x 1000 x 1.04 x 1.10 = 80080
    same("68600", t.valueOn(LocalDate.of(2025, 2, 28)));
    same("80080", t.valueOn(LocalDate.of(2025, 3, 1)));
    same("11480", t.gainOf(works));
    assertNull(t.gainOf(change(LocalDate.of(2024, 1, 1), null, "A4", null)), "no quote that day");
  }

  private static final RealEstateChange FIRST = change(BOUGHT, "70", "F", "FAIR");

  @Test
  void theFirstChangeHasNoGainEvenWithAnEstimateOnItsDay() {
    RealEstate flat = estate(BOUGHT, "50000");
    flat.setCadastralSurfaceM2(d("80"));
    var t = new RealEstateTimeline(flat, List.of(), List.of(quote(2022, 2, "1000", "1000")), List.of(FIRST), Map.of());
    assertNotNull(t.estimateOn(BOUGHT), "there is an estimate that day");
    assertNull(t.gainOf(FIRST), "but nothing before the first change to compare with");
  }

  @Test
  void onOneDayAValuationWinsOverThePurchaseWhichWinsOverTheEstimate() {
    RealEstate flat = estate(BOUGHT, "50000");
    var quotes = List.of(quote(2022, 2, "1000", "1000"));
    var changes = List.of(change(BOUGHT, "70", null, null));
    var t = new RealEstateTimeline(flat, List.of(), quotes, changes, Map.of());
    same("50000", t.valueOn(BOUGHT));
    var withValuation = new RealEstateTimeline(flat, List.of(valuation(BOUGHT, "60000", "MANUAL")), quotes, changes,
        Map.of());
    same("60000", withValuation.valueOn(BOUGHT));
    assertEquals("MANUAL", withValuation.pointOn(BOUGHT.plusDays(10)).kind());
  }

  /**
   * The migration makes the old value a valuation on the purchase date (today without one): every day gets the value
   * it had before, whatever the purchase price.
   */
  @Test
  void theMigratedValueKeepsTheNetWorthOfThePastAsItWas() {
    RealEstate withDate = estate(BOUGHT, "50000");
    var t = new RealEstateTimeline(withDate, List.of(valuation(BOUGHT, "90000", "MIGRATED")), List.of(), List.of(),
        Map.of());
    assertNull(t.valueOn(BOUGHT.minusDays(1)));
    for (LocalDate day = BOUGHT; day.isBefore(BOUGHT.plusYears(5)); day = day.plusDays(17)) {
      same("90000", t.valueOn(day));
    }
    RealEstate withoutDate = estate(null, null);
    var u = new RealEstateTimeline(withoutDate, List.of(valuation(LocalDate.of(2026, 12, 2), "120000", "MIGRATED")),
        List.of(), List.of(), Map.of());
    same("120000", u.valueOn(LocalDate.of(2001, 1, 1)));
    same("120000", u.valueOn(LocalDate.of(2027, 1, 1)));
  }

  @Test
  void theNetWorthCountsTheShareOwned() {
    RealEstate half = estate(BOUGHT, "50000");
    half.setOwnershipPercent(d("50"));
    var t = new RealEstateTimeline(half, List.of(), List.of(), List.of(), Map.of());
    same("50000", t.valueOn(BOUGHT));
    same("25000", t.ownedValueOn(BOUGHT));
    RealEstate all = estate(BOUGHT, "50000");
    same("50000", new RealEstateTimeline(all, List.of(), List.of(), List.of(), Map.of()).ownedValueOn(BOUGHT));
  }

  @Test
  void theCharacteristicsAddUpChangeAfterChange() {
    RealEstate flat = estate(BOUGHT, null);
    flat.setCadastralSurfaceM2(d("80"));
    RealEstateChange first = change(BOUGHT, null, "F", "FAIR");
    first.setExtras("CELLAR,BALCONY");
    RealEstateChange second = change(LocalDate.of(2024, 5, 1), null, "C", null);
    RealEstateChange third = change(LocalDate.of(2025, 5, 1), "75", null, null);
    third.setExtras("");
    var t = new RealEstateTimeline(flat, List.of(), List.of(), List.of(third, first, second), Map.of());
    var c = t.characteristicsOn(LocalDate.of(2024, 6, 1));
    same("80", c.surfaceM2());
    assertEquals("C", c.energyClass());
    assertEquals("FAIR", c.condition());
    assertEquals(List.of("CELLAR", "BALCONY"), c.extras());
    var later = t.characteristicsOn(LocalDate.of(2025, 5, 1));
    same("75", later.surfaceM2());
    assertEquals(List.of(), later.extras());
    assertEquals("F", t.characteristicsBefore(LocalDate.of(2024, 5, 1)).energyClass());
    assertNull(t.valueOn(LocalDate.of(2025, 6, 1)), "no price, no quote, no valuation: no value");
  }

  @Test
  void everyOptionHasAFactorBetweenTheLimits() {
    for (var c : RealEstateCoefficients.ALL) {
      assertFalse(c.options().isEmpty());
      for (var o : c.options()) {
        assertTrue(o.factor().compareTo(RealEstateCoefficients.MIN_FACTOR) >= 0
            && o.factor().compareTo(RealEstateCoefficients.MAX_FACTOR) <= 0, c.code() + " " + o.code());
      }
    }
    same("1", RealEstateCoefficients.factor("ENERGY", "E"));
    same("1", RealEstateCoefficients.factor("CONDITION", "FAIR"));
  }

  @Test
  void theMarkersOfWorksOnAHomeAreFoundInTheDescription() {
    assertTrue(RealEstateService.marker("BONIFICO PARLANTE  ART. 16-BIS TUIR lavori"));
    assertTrue(RealEstateService.marker("Bonifico per Ristrutturazione edilizia"));
    assertTrue(RealEstateService.marker("detrazione 16 bis"));
    assertFalse(RealEstateService.marker("Supermarket"));
    assertFalse(RealEstateService.marker(null));
  }
}
