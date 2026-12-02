package com.rondinella.moneymanageapi.realestate;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pages of the Agenzia delle Entrate OMI consultation, saved as they came (src/test/resources/omi, a public zone of
 * a big city, 2026 half 1): the semesters of a province, the zones of a municipality, the quotes of a zone, an error.
 */
class OmiSiteTests {

  static String page(String name) {
    try (InputStream in = OmiSiteTests.class.getResourceAsStream("/omi/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void same(String expected, BigDecimal actual) {
    assertNotNull(actual);
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  @Test
  void theSemestersOfAProvinceNewestFirst() {
    List<String> semesters = OmiSite.parseSemesters(page("semesters.htm"));
    assertEquals("20261", semesters.getFirst());
    assertTrue(semesters.containsAll(List.of("20252", "20251", "20222")));
    assertTrue(semesters.stream().allMatch(s -> s.matches("\\d{4}[12]")));
  }

  @Test
  void theZonesOfAMunicipalityWithCodeAndBand() {
    List<OmiSite.Zone> zones = OmiSite.parseZones(page("zones.htm"));
    assertTrue(zones.size() > 5);
    OmiSite.Zone c3 = zones.stream().filter(z -> z.code().equals("C3")).findFirst().orElseThrow();
    assertTrue(c3.id().matches("[A-Z]{2}\\d+"), c3.id());
    assertTrue(c3.band().startsWith("Semicentrale/"), c3.band());
  }

  @Test
  void theQuotesOfAZoneRowByRow() {
    List<OmiSite.Row> rows = OmiSite.parseQuotes(page("result.htm"));
    assertEquals(4, rows.size());
    OmiSite.Row economic = rows.stream().filter(r -> r.type().equals("Abitazioni di tipo economico")).findFirst()
        .orElseThrow();
    assertEquals("NORMALE", economic.condition());
    same("2400", economic.saleMin());
    same("2700", economic.saleMax());
    same("7", economic.rentMin());
    same("11", economic.rentMax());
    OmiSite.Row best = rows.get(1);
    assertEquals("Abitazioni civili", best.type());
    assertEquals("OTTIMO", best.condition(), "the site writes Ottimo, kept upper case");
    same("3000", best.saleMin());
    assertNull(best.rentMin(), "no rent quote for that row");
    same("9.5", rows.getFirst().rentMin());
  }

  @Test
  void anErrorPageOrAnotherPageIsNotData() {
    OmiSite.SiteException e = assertThrows(OmiSite.SiteException.class, () -> OmiSite.parseQuotes(page("error.htm")));
    assertEquals("NO_DATA", e.code());
    assertEquals("BAD_PAGE", assertThrows(OmiSite.SiteException.class,
        () -> OmiSite.parseQuotes("<html><body>maintenance</body></html>")).code());
    assertEquals("BAD_PAGE", assertThrows(OmiSite.SiteException.class,
        () -> OmiSite.parseSemesters(page("result.htm"))).code());
  }

  @Test
  void italianNumbers() {
    same("1100", OmiSite.number("1.100"));
    same("4.9", OmiSite.number("4,9"));
    same("1250.5", OmiSite.number(" 1.250,5 "));
    assertNull(OmiSite.number(""));
    assertNull(OmiSite.number("n.d."));
  }
}
