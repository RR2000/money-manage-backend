package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.realestate.RealEstate;
import com.rondinella.moneymanageapi.realestate.RealEstateTimeline;
import com.rondinella.moneymanageapi.realestate.RealEstateValuation;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Real estate: cadastral data, the value over time (quotes, changes, valuations) in the property page and in the net
 * worth, the costs of a change and the bank movements that could be them, and the migration of the old value.
 * Made-up data only.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class RealEstateTests {

  private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;
  @Autowired
  ManualMovements movements;
  @Autowired
  DataSource dataSource;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private String register(boolean sampleData) throws Exception {
    String body = "{\"username\":\"r" + UUID.randomUUID().toString().substring(0, 8)
        + "\",\"password\":\"password123\",\"sampleData\":" + sampleData + "}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    Matcher m = TOKEN.matcher(json);
    assertTrue(m.find());
    return "Bearer " + m.group(1);
  }

  private static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }

  private JsonNode get(String auth, String url, String... params) throws Exception {
    MockHttpServletRequestBuilder request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url)
        .header("Authorization", auth);
    for (int i = 0; i + 1 < params.length; i += 2) {
      request.param(params[i], params[i + 1]);
    }
    return JSON.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private JsonNode send(MockHttpServletRequestBuilder request, String auth, String body, int status) throws Exception {
    String json = mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
    return json.isEmpty() ? null : JSON.readTree(json);
  }

  private void refused(MockHttpServletRequestBuilder request, String auth, String body, String code) throws Exception {
    mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest()).andExpect(status().reason(code));
  }

  private static void same(String expected, JsonNode actual) {
    assertNotNull(actual);
    assertFalse(actual.isNull(), "expected " + expected);
    assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), expected + " != " + actual);
  }

  /** a made-up flat bought two years ago, 50000 */
  private long flat(String auth, LocalDate bought) throws Exception {
    return send(post("/api/realestate"), auth, "{\"name\":\"Flat (example)\",\"purchaseDate\":\"" + bought
        + "\",\"purchasePrice\":50000,\"currency\":\"EUR\"}", 201).get("id").asLong();
  }

  @Test
  void theCadastralDataAreSavedCheckedAndOptional() throws Exception {
    String auth = register(false);
    JsonNode saved = send(post("/api/realestate"), auth, "{\"name\":\"Flat (example)\",\"currentEstimatedValue\":100000,"
        + "\"currency\":\"EUR\",\"municipality\":\"Example town\",\"municipalityCode\":\"z999\",\"cadastralSheet\":\"12\","
        + "\"cadastralParcel\":\"345\",\"cadastralSubunit\":\"6\",\"cadastralCategory\":\"a/3\",\"cadastralClass\":\"2\","
        + "\"cadastralRooms\":5.5,\"cadastralSurfaceM2\":81,\"surfaceExclUncoveredM2\":78,\"cadastralIncome\":456.78,"
        + "\"ownershipPercent\":50,\"floor\":\"3, S1\",\"yearBuilt\":1970}", 201);
    assertEquals("Z999", saved.get("municipalityCode").asString());
    assertEquals("A/3", saved.get("cadastralCategory").asString());
    same("5.5", saved.get("cadastralRooms"));
    same("50", saved.get("ownershipPercent"));
    assertEquals(1970, saved.get("yearBuilt").asInt());
    same("100000", saved.get("currentEstimatedValue"));

    // half owned: the assets count half of it
    JsonNode assets = get(auth, "/api/assets");
    same("50000", assets.get("totals").get(0).get("realEstate"));
    same("100000", assets.get("realEstates").get(0).get("currentEstimatedValue"));
    assertEquals("MANUAL", assets.get("realEstates").get(0).get("valueKind").asString());

    String base = "{\"name\":\"x\",\"currentEstimatedValue\":1,\"currency\":\"EUR\",";
    refused(post("/api/realestate"), auth, base + "\"municipalityCode\":\"9999\"}", "MUNICIPALITY_CODE");
    refused(post("/api/realestate"), auth, base + "\"cadastralCategory\":\"Z/3\"}", "CADASTRAL_CATEGORY");
    refused(post("/api/realestate"), auth, base + "\"cadastralSheet\":\"12-b\"}", "CADASTRAL_ID");
    refused(post("/api/realestate"), auth, base + "\"cadastralRooms\":5.3}", "ROOMS_RANGE");
    refused(post("/api/realestate"), auth, base + "\"cadastralSurfaceM2\":0}", "SURFACE_RANGE");
    refused(post("/api/realestate"), auth, base + "\"ownershipPercent\":101}", "SHARE_RANGE");
    refused(post("/api/realestate"), auth, base + "\"yearBuilt\":" + (today().getYear() + 1) + "}", "YEAR_RANGE");
    refused(post("/api/realestate"), auth, "{\"name\":\"x\",\"currency\":\"EUR\"}", "AMOUNT_REQUIRED");

    // a purchase price is enough: the value is the price from the purchase date on
    long id = flat(auth, today().minusYears(2));
    JsonNode details = get(auth, "/api/realestate/" + id + "/details");
    same("50000", details.get("value"));
    assertEquals("PURCHASE", details.get("kind").asString());
    assertTrue(details.get("estimate").isNull(), "no quote, no estimate");
    assertEquals(6, details.get("coefficients").size());
  }

  @Test
  void theValueFollowsTheQuotesAndTheChangesInThePageAndInTheNetWorth() throws Exception {
    String auth = register(false);
    // semesters: s0 is the one of today, s2 two semesters before
    LocalDate s0 = LocalDate.of(today().getYear(), today().getMonthValue() <= 6 ? 1 : 7, 1);
    LocalDate s1 = s0.minusMonths(6);
    LocalDate s2 = s0.minusMonths(12);
    LocalDate bought = s2.minusMonths(3);
    long id = flat(auth, bought);
    for (LocalDate s : List.of(s2, s1, s0)) {
      send(put("/api/realestate/{id}/omi/{y}/{h}", id, s.getYear(), s.getMonthValue() == 1 ? 1 : 2), auth,
          "{\"minPerM2\":900,\"maxPerM2\":1100,\"zone\":\"C1\"}", 200);
    }
    send(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + bought
        + "\",\"note\":\"As bought\",\"surfaceM2\":66,\"energyClass\":\"F\",\"condition\":\"FAIR\"}", 201);
    // the surface grows in the middle of s1, the works come at the start of s0 + 10 days
    LocalDate bigger = s1.plusMonths(2).plusDays(7);
    send(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + bigger + "\",\"surfaceM2\":70}", 201);
    LocalDate works = s0.plusDays(10).isAfter(today()) ? today() : s0.plusDays(10);
    JsonNode renovation = send(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + works
        + "\",\"energyClass\":\"c\",\"condition\":\"RENOVATED\",\"extras\":[\"CELLAR\"]}", 201);
    // 70 x 1000 x 0.98 before, 70 x 1000 x 1.04 x 1.10 x 1.02 after
    same("13082", renovation.get("gain"));

    JsonNode details = get(auth, "/api/realestate/" + id + "/details");
    same("81682", details.get("value"));
    assertEquals("ESTIMATE", details.get("kind").asString());
    JsonNode estimate = details.get("estimate");
    same("1000", estimate.get("basePerM2"));
    same("70", estimate.get("surfaceM2"));
    same("73513", estimate.get("low"));
    same("89850", estimate.get("high"));
    assertEquals("C1", estimate.get("zone").asString());
    assertEquals(3, details.get("changes").size());
    assertEquals(3, details.get("quotes").size());
    // purchase, s2 (66 m2), s1 (66 m2), bigger (70), s0 (70, same value: one step less is fine), works
    JsonNode points = details.get("points");
    assertEquals("PURCHASE", points.get(0).get("kind").asString());
    same("64680", points.get(1).get("value"));

    // the net worth: price before s2, then the estimate, the bigger flat, the works
    JsonNode nw = get(auth, "/api/net-worth", "from", bought.toString()).get("points");
    same("50000", nw.get(0).get("realEstate"));
    for (JsonNode p : nw) {
      LocalDate day = LocalDate.parse(p.get("date").asString());
      String expected = day.isBefore(s2) ? "50000" : day.isBefore(bigger) ? "64680"
          : day.isBefore(works) ? "68600" : "81682";
      same(expected, p.get("realEstate"));
    }
    assertNull(nonZeroBefore(get(auth, "/api/net-worth", "from", bought.minusMonths(2).toString()), bought));

    // a valuation of the user wins from its day until the next point
    send(post("/api/realestate/{id}/valuations", id), auth, "{\"valuedOn\":\"" + today()
        + "\",\"value\":90000,\"note\":\"Offer (example)\"}", 201);
    same("90000", get(auth, "/api/realestate/" + id + "/details").get("value"));
    same("90000", get(auth, "/api/assets").get("totals").get(0).get("realEstate"));

    // own factors
    send(put("/api/realestate/{id}/factors", id), auth,
        "[{\"coefficient\":\"ENERGY\",\"option\":\"C\",\"factor\":1.1}]", 200);
    JsonNode again = get(auth, "/api/realestate/" + id + "/details");
    assertEquals(1, again.get("factors").size());
    assertTrue(again.get("estimate").get("factors").get(0).get("own").asBoolean());
    refused(put("/api/realestate/{id}/factors", id), auth, "[{\"coefficient\":\"ENERGY\",\"option\":\"Z\",\"factor\":1}]", "OPTION");
    refused(put("/api/realestate/{id}/factors", id), auth, "[{\"coefficient\":\"ENERGY\",\"option\":\"C\",\"factor\":2}]", "FACTOR_RANGE");

    // the rules of changes and quotes
    refused(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + bought + "\"}", "CHANGE_DATE_TAKEN");
    refused(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + today().plusDays(1) + "\"}", "DATE_IN_FUTURE");
    refused(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"2020-01-01\",\"condition\":\"SHINY\"}", "OPTION");
    refused(post("/api/realestate/{id}/changes", id), auth, "{\"note\":\"x\"}", "DATE_REQUIRED");
    refused(put("/api/realestate/{id}/omi/{y}/{h}", id, 2020, 3), auth, "{\"minPerM2\":1,\"maxPerM2\":2}", "SEMESTER");
    refused(put("/api/realestate/{id}/omi/{y}/{h}", id, today().getYear() + 1, 1), auth, "{\"minPerM2\":1,\"maxPerM2\":2}", "SEMESTER");
    refused(put("/api/realestate/{id}/omi/{y}/{h}", id, 2020, 1), auth, "{\"minPerM2\":2,\"maxPerM2\":1}", "OMI_RANGE");

    // deleting the works takes the step away
    long renovationId = renovation.get("id").asLong();
    mvc.perform(delete("/api/realestate/{id}/changes/{c}", id, renovationId).header("Authorization", auth))
        .andExpect(status().isNoContent());
    assertEquals(2, get(auth, "/api/realestate/" + id + "/details").get("changes").size());
  }

  private static JsonNode nonZeroBefore(JsonNode answer, LocalDate day) {
    for (JsonNode p : answer.get("points")) {
      if (LocalDate.parse(p.get("date").asString()).isBefore(day) && p.get("realEstate").decimalValue().signum() != 0) {
        return p;
      }
    }
    return null;
  }

  @Test
  void theCostsOfAChangeCanComeFromTheBankMovementsWhichStayAsTheyWere() throws Exception {
    String auth = register(false);
    LocalDate works = today().minusMonths(2);
    long id = flat(auth, today().minusYears(3));
    long change = send(post("/api/realestate/{id}/changes", id), auth, "{\"effectiveOn\":\"" + works
        + "\",\"energyClass\":\"C\"}", 201).get("id").asLong();
    long when = LocalDateTime.of(works.minusDays(30), java.time.LocalTime.NOON).atZone(ZoneId.systemDefault())
        .toInstant().toEpochMilli();
    movements.add(auth, "["
        + "{\"account\":\"Checking (example)\",\"datetime\":" + when + ",\"description\":\"Bonifico parlante art. 16-bis "
        + "Example Builder\",\"amount\":-800,\"fee\":0,\"currency\":\"EUR\"},"
        + "{\"account\":\"Checking (example)\",\"datetime\":" + (when + 1000) + ",\"description\":\"Big purchase (example)\","
        + "\"amount\":-5000,\"fee\":0,\"currency\":\"EUR\"},"
        + "{\"account\":\"Checking (example)\",\"datetime\":" + (when + 2000) + ",\"description\":\"Coffee (example)\","
        + "\"amount\":-2,\"fee\":0,\"currency\":\"EUR\"},"
        + "{\"account\":\"Checking (example)\",\"datetime\":" + (when + 3000) + ",\"description\":\"Salary (example)\","
        + "\"amount\":3000,\"fee\":0,\"currency\":\"EUR\"}]");

    JsonNode found = get(auth, "/api/realestate/" + id + "/changes/" + change + "/candidates");
    JsonNode list = found.get("movements");
    assertEquals(2, list.size(), "the transfer with the markers and the large payment; not the coffee or the salary");
    assertTrue(list.get(0).get("marker").asBoolean(), "markers first");
    same("-800", list.get(0).get("amount"));
    assertFalse(list.get(1).get("marker").asBoolean());
    assertFalse(list.get(0).get("linked").asBoolean());
    assertEquals(works.minusDays(365).toString(), found.get("from").asString());
    JsonNode narrow = get(auth, "/api/realestate/" + id + "/changes/" + change + "/candidates", "before", "10");
    assertEquals(0, narrow.get("movements").size());
    refused(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .get("/api/realestate/{id}/changes/{c}/candidates", id, change).param("before", "5000"), auth, "", "WINDOW_RANGE");

    long transfer = list.get(0).get("id").asLong();
    String before = JSON.writeValueAsString(get(auth, "/api/money-accounts").get(0));
    JsonNode cost = send(post("/api/realestate/{id}/changes/{c}/costs", id, change), auth,
        "{\"bankTransactionId\":" + transfer + "}", 201);
    same("800", cost.get("amount"));
    assertEquals(works.minusDays(30).toString(), cost.get("paidOn").asString());
    assertEquals(transfer, cost.get("bankTransactionId").asLong());
    send(post("/api/realestate/{id}/changes/{c}/costs", id, change), auth,
        "{\"amount\":1200,\"paidOn\":\"" + works + "\",\"note\":\"Architect (example)\"}", 201);
    send(post("/api/realestate/{id}/changes/{c}/costs", id, change), auth, "{\"note\":\"Unknown amount (example)\"}", 201);
    refused(post("/api/realestate/{id}/changes/{c}/costs", id, change), auth,
        "{\"bankTransactionId\":" + transfer + "}", "ALREADY_LINKED");
    long salary = JSON.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/api/money-accounts/movements").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
            .content("{\"q\":\"Salary\"}")).andReturn().getResponse().getContentAsString())
        .get("items").get(0).get("id").asLong();
    refused(post("/api/realestate/{id}/changes/{c}/costs", id, change), auth,
        "{\"bankTransactionId\":" + salary + "}", "NOT_OUTGOING");

    assertEquals(before, JSON.writeValueAsString(get(auth, "/api/money-accounts").get(0)), "the movements did not change");
    assertTrue(get(auth, "/api/realestate/" + id + "/changes/" + change + "/candidates").get("movements").get(0)
        .get("linked").asBoolean());
    JsonNode view = get(auth, "/api/realestate/" + id + "/details").get("changes").get(0);
    assertEquals(3, view.get("costs").size());
    same("2000", view.get("spent"));
    assertEquals(1, view.get("otherCosts").asInt(), "the cost without an amount");
  }

  @Test
  void theEstimateOfWhatIsGivenSavesNothing() throws Exception {
    String auth = register(false);
    JsonNode e = send(post("/api/realestate/estimate"), auth, "{\"surfaceM2\":100,\"minPerM2\":1000,\"maxPerM2\":2000,"
        + "\"energyClass\":\"A4\",\"floorLift\":\"GROUND\",\"extras\":[\"GARAGE\"],"
        + "\"factors\":[{\"coefficient\":\"EXTRAS\",\"option\":\"GARAGE\",\"factor\":1.1}]}", 200);
    // 100 x 1500 x 1.15 x 0.90 x 1.1
    same("170775", e.get("value"));
    same("113850", e.get("low"));
    same("227700", e.get("high"));
    refused(post("/api/realestate/estimate"), auth, "{\"minPerM2\":1000,\"maxPerM2\":2000}", "SURFACE_RANGE");
    assertEquals(0, get(auth, "/api/realestate").size());
    assertEquals(6, get(auth, "/api/realestate/coefficients").size());
  }

  @Test
  void anotherUserSeesNothingOfAProperty() throws Exception {
    String alice = register(false);
    String bob = register(false);
    long id = flat(alice, today().minusYears(1));
    long change = send(post("/api/realestate/{id}/changes", id), alice, "{\"effectiveOn\":\"" + today()
        + "\",\"energyClass\":\"B\"}", 201).get("id").asLong();
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .get("/api/realestate/{id}/details", id).header("Authorization", bob)).andExpect(status().isNotFound());
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .get("/api/realestate/{id}/changes/{c}/candidates", id, change).header("Authorization", bob))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/realestate/{id}/changes/{c}/costs", id, change).header("Authorization", bob)
        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1}")).andExpect(status().isNotFound());
  }

  /**
   * The migration on rows saved before it: every property gets its value as a valuation, and its value on every day of
   * the net worth is the one it had before (from the purchase date on, on every day without one). The one difference:
   * a property without a value (possible only in rows older than the checks) now counts its purchase price.
   */
  @Test
  void theMigrationKeepsTheValueOfEveryDayOfThePast() {
    String schema = "migration_" + UUID.randomUUID().toString().substring(0, 8);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    try {
      // up to the migration before this one, whatever its number
      var all = Flyway.configure().dataSource(dataSource).schemas(schema).locations("classpath:db/tenant").load()
          .info().all();
      String before = null;
      for (var m : all) {
        if (m.getDescription().equals("real estate valuation")) {
          break;
        }
        before = m.getVersion().getVersion();
      }
      assertNotNull(before);
      Flyway.configure().dataSource(dataSource).schemas(schema).locations("classpath:db/tenant").target(before).load()
          .migrate();
      jdbc.update("INSERT INTO " + schema + ".real_estate (name, purchase_date, purchase_price, current_estimated_value,"
          + " currency) VALUES ('Bought (example)', DATE '2015-03-10', 100000, 150000, 'EUR'),"
          + " ('No date (example)', NULL, NULL, 80000, 'EUR'), ('No value (example)', DATE '2018-01-01', 90000, NULL, NULL)");
      Flyway.configure().dataSource(dataSource).schemas(schema).locations("classpath:db/tenant").load().migrate();

      List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.id, r.name, r.purchase_date, r.purchase_price,"
          + " r.current_estimated_value, v.valued_on, v.value, v.source FROM " + schema + ".real_estate r LEFT JOIN "
          + schema + ".real_estate_valuation v ON v.real_estate_id = r.id ORDER BY r.id");
      assertEquals(3, rows.size());
      for (Map<String, Object> row : rows) {
        RealEstate estate = new RealEstate();
        estate.setId(((Number) row.get("id")).longValue());
        estate.setPurchaseDate(row.get("purchase_date") == null ? null : ((java.sql.Date) row.get("purchase_date")).toLocalDate());
        estate.setPurchasePrice((BigDecimal) row.get("purchase_price"));
        BigDecimal old = (BigDecimal) row.get("current_estimated_value");
        List<RealEstateValuation> valuations = List.of();
        if (row.get("valued_on") != null) {
          RealEstateValuation v = new RealEstateValuation();
          v.setValuedOn(((java.sql.Date) row.get("valued_on")).toLocalDate());
          v.setValue((BigDecimal) row.get("value"));
          v.setSource((String) row.get("source"));
          assertEquals("MIGRATED", v.getSource());
          valuations = List.of(v);
        }
        RealEstateTimeline timeline = new RealEstateTimeline(estate, valuations, List.of(), List.of(), Map.of());
        for (YearMonth m = YearMonth.of(2010, 1); !m.isAfter(YearMonth.from(today()).plusYears(1)); m = m.plusMonths(1)) {
          LocalDate day = m.atEndOfMonth();
          boolean owned = estate.getPurchaseDate() == null || !estate.getPurchaseDate().isAfter(day);
          BigDecimal now = timeline.valueOn(day);
          if (!owned) {
            assertNull(now, row.get("name") + " " + day);
          } else if (old != null) {
            assertNotNull(now, row.get("name") + " " + day);
            assertEquals(0, old.compareTo(now), row.get("name") + " " + day);
          } else {
            // the one difference: a property without a value did not count, now its purchase price does
            assertEquals(0, estate.getPurchasePrice().compareTo(now), row.get("name") + " " + day);
          }
        }
      }
    } finally {
      jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }
  }
}
