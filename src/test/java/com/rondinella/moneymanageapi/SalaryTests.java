package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.salary.PayslipFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Made-up payslips and a certificate through the API: a dry run, the write, nothing doubled or changed the second
 * time; the net pay found in the bank, the year checked against the certificate; a pension fund's estimate rebuilt
 * from the TFR the payslips paid in.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class SalaryTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;

  @Autowired
  ManualMovements movements;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private String register() throws Exception {
    String body = "{\"username\":\"sa" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode upload(String auth, boolean dryRun, byte[]... pdfs) throws Exception {
    MockMultipartHttpServletRequestBuilder request = multipart("/api/salary/import");
    int i = 0;
    for (byte[] pdf : pdfs) {
      request.file(new MockMultipartFile("files", "file-" + i++ + ".pdf", "application/pdf", pdf));
    }
    return JSON.readTree(mvc.perform(request.param("dryRun", String.valueOf(dryRun)).header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private JsonNode call(String auth, String method, String path, String body, int expected) throws Exception {
    var request = switch (method) {
      case "POST" -> post(path);
      case "PUT" -> put(path);
      case "DELETE" -> delete(path);
      default -> get(path);
    };
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    String out = mvc.perform(request.header("Authorization", auth)).andExpect(status().is(expected)).andReturn()
        .getResponse().getContentAsString();
    return out.isEmpty() ? null : JSON.readTree(out);
  }

  private static void same(String expected, JsonNode actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), expected + " <> " + actual);
  }

  @Test
  void importedOnceMatchedToTheBankAndCheckedAgainstTheCertificate() throws Exception {
    String auth = register();
    byte[] december = PayslipFixtures.december();
    byte[] thirteenth = PayslipFixtures.thirteenth();
    byte[] march = PayslipFixtures.march();
    byte[] certificate = PayslipFixtures.certificate2025();

    JsonNode dry = upload(auth, true, december, thirteenth, march, certificate, december, PayslipFixtures.notAddingUp(),
        "not a pdf".getBytes());
    assertTrue(dry.get("dryRun").asBoolean());
    assertEquals(3, dry.get("payslipsAdded").asInt());
    assertEquals(1, dry.get("certificatesAdded").asInt());
    JsonNode files = dry.get("files");
    assertEquals("NEW", files.get(0).get("status").asString());
    assertEquals("2025-12", files.get(0).get("period").asString());
    assertEquals("2025-12-13", files.get(1).get("period").asString());
    assertEquals("CERTIFICATE", files.get(3).get("kind").asString());
    assertEquals("THERE", files.get(4).get("status").asString(), "the same payslip twice in a batch is added once");
    assertEquals("NOT_ADDING_UP", files.get(5).get("status").asString());
    assertEquals("UNREADABLE", files.get(6).get("status").asString());
    assertEquals(0, call(auth, "GET", "/api/salary", null, 200).get("months").size(), "a dry run writes nothing");

    // the December net and the thirteenth paid together, one credit of the bank
    movements.add(auth, "[{\"account\":\"Conto Esempio\",\"datetime\":\"2025-12-18T10:00:00.000+00:00\","
        + "\"description\":\"Accredito stipendio ESEMPIO SERVIZI\",\"amount\":3046.20,\"currency\":\"EUR\"},"
        + "{\"account\":\"Conto Esempio\",\"datetime\":\"2026-03-27T10:00:00.000+00:00\","
        + "\"description\":\"Bonifico ESEMPIO SERVIZI\",\"amount\":1690.00,\"currency\":\"EUR\"}]");

    JsonNode written = upload(auth, false, december, thirteenth, march, certificate);
    assertEquals(3, written.get("payslipsAdded").asInt());
    JsonNode again = upload(auth, false, december, thirteenth, march, certificate);
    assertEquals(0, again.get("payslipsAdded").asInt());
    assertEquals(0, again.get("certificatesAdded").asInt());
    assertEquals("THERE", again.get("files").get(0).get("status").asString());

    JsonNode overview = call(auth, "GET", "/api/salary", null, 200);
    JsonNode months = overview.get("months");
    assertEquals(3, months.size());
    JsonNode dec = months.get(0);
    assertFalse(dec.get("thirteenth").asBoolean());
    same("3046.20", dec.get("netOfPayDay"));
    same("3046.20", dec.get("bank").get("amount"));
    same("0", dec.get("bank").get("difference"));
    assertEquals(dec.get("bank").get("transactionId").asLong(), months.get(1).get("bank").get("transactionId").asLong());
    JsonNode mar = months.get(2);
    same("-6.25", mar.get("bank").get("difference"));
    same("100.00", mar.get("bonus"));
    same("30.00", mar.get("overtime"));
    same("150.00", mar.get("tfrToFund"));
    same("2000.00", months.get(1).get("thirteenthPay"));
    same("2000.00", mar.get("basePay"));
    same("0", months.get(1).get("basePay"));

    JsonNode y2025 = overview.get("years").get(0);
    assertEquals(2025, y2025.get("year").asInt());
    assertEquals(2, y2025.get("payslips").asInt());
    for (JsonNode check : y2025.get("checks")) {
      String name = check.get("name").asString();
      switch (name) {
        case "income" -> same("-22367.60", check.get("difference"));
        case "incomeTax" -> same("-2413.80", check.get("difference"));
        case "social" -> same("-2082.40", check.get("difference"));
        case "regionalTax", "municipalBalance" -> same("0", check.get("difference"));
        default -> fail("unexpected check " + name);
      }
    }
    assertEquals(5, y2025.get("checks").size());
    same("430.00", overview.get("tfrToFund"));

    long marchId = mar.get("id").asLong();
    assertEquals(9, call(auth, "GET", "/api/salary/payslips/" + marchId + "/lines", null, 200).size());

    // a changed payslip for a month that is there is not written over: deleted first
    call(auth, "DELETE", "/api/salary/payslips/" + marchId, null, 204);
    assertEquals(2, call(auth, "GET", "/api/salary", null, 200).get("months").size());
    call(auth, "DELETE", "/api/salary/payslips/" + marchId, null, 404);
  }

  @Test
  void aPensionFundEstimateRebuiltFromThePayslips() throws Exception {
    String auth = register();
    upload(auth, false, PayslipFixtures.december(), PayslipFixtures.thirteenth(), PayslipFixtures.march());
    long fund = call(auth, "POST", "/api/pension-funds",
        "{\"name\":\"Fondo pensione\",\"monthlyContribution\":150}", 201).get("id").asLong();
    // the fund's statement: what was paid in and what it is worth
    call(auth, "PUT", "/api/pension-funds/" + fund + "/values",
        "{\"source\":\"STATEMENT\",\"rows\":[{\"day\":\"2026-04-02\",\"contributed\":580,\"value\":450}]}", 200);

    JsonNode dry = call(auth, "POST", "/api/salary/pension-estimate/" + fund, null, 200);
    assertTrue(dry.get("dryRun").asBoolean());
    // December 140 + thirteenth 140, nothing in January and February, March 150: four month ends
    assertEquals(4, dry.get("rows").size());
    same("280.00", dry.get("rows").get(0).get("paidIn"));
    same("0", dry.get("rows").get(1).get("paidIn"));
    same("430.00", dry.get("contributed"));
    same("430.00", dry.get("fromPayslips"));
    same("-150.00", dry.get("difference"));
    assertTrue(dry.get("monthlyRate").asDouble() > 0);
    assertEquals(0, call(auth, "GET", "/api/pension-funds", null, 200).get(0).get("rows").size() - 1,
        "a dry run writes nothing");

    JsonNode written = call(auth, "POST", "/api/salary/pension-estimate/" + fund + "?dryRun=false", null, 200);
    assertFalse(written.get("dryRun").asBoolean());
    JsonNode view = call(auth, "GET", "/api/pension-funds", null, 200).get(0);
    assertEquals(5, view.get("rows").size(), "four estimated month ends and the statement");
    assertFalse(view.get("estimate").asBoolean(), "the statement is still the latest value");
  }
}
