package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.pension.PensionStatementFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * A pension fund's yearly statements through the API: a dry run writes nothing, the real import adds only what is
 * missing (never twice, never changing what is there) and is in the history; the fund is the one named like the
 * statement or the only one; the salary overview then checks the payslips' TFR against the fund's. Made-up files.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class PensionStatementsTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;
  @Autowired
  JdbcTemplate jdbc;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private record Account(String auth, String schema) {
  }

  private Account register() throws Exception {
    String name = "ps" + UUID.randomUUID().toString().substring(0, 8);
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + name + "\",\"password\":\"password123\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    long id = jdbc.queryForObject("SELECT id FROM public.users WHERE username = ?", Long.class, name);
    return new Account("Bearer " + JSON.readTree(json).get("token").asString(), "u" + id);
  }

  private JsonNode upload(Account a, Boolean dryRun, Long fundId, int expected, byte[]... pdfs) throws Exception {
    MockMultipartHttpServletRequestBuilder request = multipart("/api/pension-funds/statements");
    int i = 0;
    for (byte[] pdf : pdfs) {
      request.file(new MockMultipartFile("files", "statement-" + i++ + ".pdf", "application/pdf", pdf));
    }
    if (dryRun != null) {
      request.param("dryRun", String.valueOf(dryRun));
    }
    if (fundId != null) {
      request.param("fundId", String.valueOf(fundId));
    }
    return JSON.readTree(mvc.perform(request.header("Authorization", a.auth())).andExpect(status().is(expected))
        .andReturn().getResponse().getContentAsString());
  }

  private JsonNode call(Account a, String method, String path, String body, int expected) throws Exception {
    var request = switch (method) {
      case "POST" -> post(path);
      case "PUT" -> put(path);
      default -> get(path);
    };
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    String out = mvc.perform(request.header("Authorization", a.auth())).andExpect(status().is(expected)).andReturn()
        .getResponse().getContentAsString();
    return out.isEmpty() ? null : JSON.readTree(out);
  }

  private int count(Account a, String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + a.schema() + "." + table, Integer.class);
  }

  private void payslip(Account a, int year, int month, String tfr) {
    jdbc.update("INSERT INTO " + a.schema() + ".payslip (employer, year, month, thirteenth, gross, deductions, net, "
        + "social, regional_tax, municipal_tax, tfr_to_fund, tfr_to_treasury, imported_at) "
        + "VALUES ('ESEMPIO SERVIZI', ?, ?, false, 2000, 600, 1400, 180, 0, 0, ?, 0, now())", year, month,
        new BigDecimal(tfr));
  }

  private static void same(String expected, JsonNode actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), expected + " <> " + actual);
  }

  private static JsonNode find(JsonNode array, String field, String value) {
    for (JsonNode n : array) {
      if (n.get(field).asString().equals(value)) {
        return n;
      }
    }
    throw new AssertionError(value + " not in " + array);
  }

  @Test
  void aDryRunFirstThenOnlyWhatIsMissingIsAddedAndTheTfrIsChecked() throws Exception {
    Account a = register();
    byte[] y2022 = PensionStatementFixtures.statement2022();
    byte[] y2023 = PensionStatementFixtures.statement2023();

    // a dry run by default: nothing written, not even the fund it would create
    JsonNode dry = upload(a, null, null, 200, y2022, y2023, "not a pdf".getBytes());
    assertTrue(dry.get("dryRun").asBoolean());
    assertTrue(dry.get("newFund").asBoolean());
    assertTrue(dry.get("fundId").isNull());
    assertEquals("Previdenza Esempio", dry.get("fund").asString());
    assertEquals(2, dry.get("statementsAdded").asInt());
    assertEquals(9, dry.get("movementsAdded").asInt());
    assertEquals("NEW", dry.get("files").get(0).get("status").asString());
    assertEquals(2022, dry.get("files").get(0).get("year").asInt());
    same("423.78", dry.get("files").get(0).get("value"));
    assertEquals("UNREADABLE", dry.get("files").get(2).get("status").asString());
    for (String t : List.of("pension_fund", "pension_fund_statement", "pension_fund_holding", "pension_fund_movement",
        "import_log")) {
      assertEquals(0, count(a, t), t + ": a dry run writes nothing");
    }

    // one year, then both: the year that is there is recognised, its operations are not added again
    JsonNode first = upload(a, false, null, 200, y2022);
    assertEquals(5, first.get("movementsAdded").asInt());
    long fundId = first.get("fundId").asLong();
    JsonNode both = upload(a, false, null, 200, y2022, y2023);
    assertEquals(fundId, both.get("fundId").asLong());
    assertFalse(both.get("newFund").asBoolean());
    assertEquals("THERE", both.get("files").get(0).get("status").asString());
    assertEquals(5, both.get("files").get(0).get("movementsThere").asInt());
    assertEquals("NEW", both.get("files").get(1).get("status").asString());
    assertEquals(4, both.get("movementsAdded").asInt());
    JsonNode again = upload(a, false, null, 200, y2023, y2022);
    assertEquals(0, again.get("movementsAdded").asInt());
    assertEquals(0, again.get("statementsAdded").asInt());
    assertEquals(1, count(a, "pension_fund"));
    assertEquals(2, count(a, "pension_fund_statement"));
    assertEquals(2, count(a, "pension_fund_holding"));
    assertEquals(9, count(a, "pension_fund_movement"));

    // another 2023 statement: nothing of it is written, nothing there changes
    PensionStatementFixtures.Spec s = PensionStatementFixtures.spec2023();
    byte[] other2023 = PensionStatementFixtures.statement(new PensionStatementFixtures.Spec(s.year(), s.startValue(),
        "751,00", s.units(), s.nav(), s.employeeTotal(), s.employeeYear(), s.tfrTotal(), s.tfrYear(), s.resultTotal(),
        s.resultYear(), s.ops(), s.totalEmployee(), s.totalTfr(), s.totalInvested()));
    JsonNode different = upload(a, false, null, 200, other2023);
    assertEquals("DIFFERENT", different.get("files").get(0).get("status").asString());
    assertEquals(9, count(a, "pension_fund_movement"));
    assertEquals(0, new BigDecimal("750.00").compareTo(jdbc.queryForObject(
        "SELECT value FROM " + a.schema() + ".pension_fund_statement WHERE year = 2023", BigDecimal.class)));

    // the history: the real imports only, with the fund and what was added
    assertEquals(4, count(a, "import_log"));
    JsonNode recent = call(a, "GET", "/api/imports/recent", null, 200);
    assertEquals("PENSION_FUND_STATEMENT", recent.get(0).get("kind").asString());
    assertFalse(recent.get(0).get("ok").asBoolean(), "the different statement was not imported");
    JsonNode second = recent.get(2);
    assertEquals("Previdenza Esempio", second.get("account").asString());
    assertEquals(4, second.get("added").asInt());
    assertEquals(5, second.get("matched").asInt());
    assertTrue(second.get("ok").asBoolean());

    // the payslips' TFR against the fund's
    payslip(a, 2022, 1, "150.00");
    payslip(a, 2022, 2, "100.00");
    payslip(a, 2022, 3, "100.00");
    payslip(a, 2022, 12, "120.00");
    payslip(a, 2023, 1, "100.00");
    payslip(a, 2023, 2, "100.00");
    payslip(a, 2023, 6, "100.00");
    payslip(a, 2023, 12, "130.00");
    payslip(a, 2024, 1, "140.00");
    JsonNode check = call(a, "GET", "/api/salary", null, 200).get("tfrCheck");
    assertEquals(1, check.get("usualLag").asInt());
    assertEquals("2023-12-31", check.get("coveredTo").asString());
    JsonNode y22 = find(check.get("years"), "year", "2022");
    same("470.00", y22.get("payslips"));
    same("350.00", y22.get("fund"));
    same("120.00", y22.get("toLaterYears"));
    same("0", y22.get("unexplained"));
    same("25.00", y22.get("employee"));
    same("10.00", y22.get("fees"));
    same("423.78", y22.get("value"));
    JsonNode y23 = find(check.get("years"), "year", "2023");
    same("430.00", y23.get("payslips"));
    same("450.00", y23.get("fund"));
    same("120.00", y23.get("fromEarlierYears"));
    same("130.00", y23.get("pending"));
    same("100.00", y23.get("unexplained"));
    JsonNode y24 = find(check.get("years"), "year", "2024");
    same("140.00", y24.get("notCovered"));
    same("0", y24.get("unexplained"));
    same("100.00", check.get("unexplained"));
    assertEquals("MISSING", find(check.get("months"), "month", "2023-06").get("status").asString());
    JsonNode december = find(check.get("months"), "month", "2022-12");
    assertEquals("RECEIVED", december.get("status").asString());
    assertEquals("2023-01-31", december.get("fundDay").asString());
    same("35.00", check.get("latest").get("employeeTotal"));
    same("660.00", check.get("latest").get("tfrTotal"));
  }

  @Test
  void theOnlyFundIsUsedAndItsValuesAndEstimateStayAsTheyAre() throws Exception {
    Account a = register();
    long id = call(a, "POST", "/api/pension-funds", "{\"name\":\"Il mio fondo\",\"monthlyContribution\":100}", 201)
        .get("id").asLong();
    call(a, "PUT", "/api/pension-funds/" + id + "/values", "{\"source\":\"STATEMENT\",\"rows\":["
        + "{\"day\":\"2023-06-30\",\"contributed\":500,\"value\":520}]}", 200);
    JsonNode before = call(a, "GET", "/api/pension-funds", null, 200);
    JsonNode written = upload(a, false, null, 200, PensionStatementFixtures.statement2022());
    assertEquals(id, written.get("fundId").asLong());
    assertFalse(written.get("newFund").asBoolean());
    assertEquals(before, call(a, "GET", "/api/pension-funds", null, 200), "the fund's values are not touched");
    assertEquals(1, count(a, "pension_fund"));
  }

  @Test
  void withSeveralFundsAndNoneNamedLikeTheStatementTheUserChooses() throws Exception {
    Account a = register();
    call(a, "POST", "/api/pension-funds", "{\"name\":\"Fondo A\"}", 201);
    long b = call(a, "POST", "/api/pension-funds", "{\"name\":\"Fondo B\"}", 201).get("id").asLong();
    JsonNode refused = upload(a, true, null, 400, PensionStatementFixtures.statement2022());
    assertEquals("PENSION_FUND_CHOICE", refused.get("code").asString());
    JsonNode chosen = upload(a, true, b, 200, PensionStatementFixtures.statement2022());
    assertEquals(b, chosen.get("fundId").asLong());
    // a fund named like the statement is found by itself
    long named = call(a, "POST", "/api/pension-funds", "{\"name\":\"Previdenza Esempio\"}", 201).get("id").asLong();
    assertEquals(named, upload(a, true, null, 200, PensionStatementFixtures.statement2022()).get("fundId").asLong());
  }
}
