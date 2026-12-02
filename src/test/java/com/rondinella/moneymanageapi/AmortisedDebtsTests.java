package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * An instalment loan with its plan and the money lent on with it (a credit that follows the loan): the balance by day,
 * the net worth over time, FIRE counting the credit. Made-up numbers.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class AmortisedDebtsTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private String register() throws Exception {
    String body = "{\"username\":\"ad" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode call(String auth, String method, String path, String body, int expected) throws Exception {
    var req = switch (method) {
      case "GET" -> get(path);
      case "POST" -> post(path);
      default -> put(path);
    };
    req.header("Authorization", auth);
    if (body != null) {
      req.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    String out = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    return out.isEmpty() ? null : JSON.readTree(out);
  }

  @Test
  void aLoanWithItsPlanAndTheMoneyLentOnWithIt() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate first = today.minusMonths(5).withDayOfMonth(10);
    JsonNode loan = call(auth, "POST", "/api/assets/debts", "{\"name\":\"Prestito\",\"currency\":\"EUR\",\"annualRate\":5,"
        + "\"monthlyPayment\":377.42,\"principal\":20000,\"firstPayment\":\"" + first + "\",\"payments\":60}", 201);
    assertTrue(loan.get("planned").asBoolean());
    double left = loan.get("balance").asDouble();
    assertTrue(left < 20000 - 4 * 290 && left > 20000 - 6 * 300, "five or six instalments paid: " + left);
    assertEquals(first.plusMonths(59).toString(), loan.get("endDate").asString());

    JsonNode credit = call(auth, "POST", "/api/assets/others", "{\"name\":\"Credito\",\"kind\":\"RECEIVABLE\","
        + "\"followsDebtId\":" + loan.get("id").asLong() + "}", 201);
    assertEquals(loan.get("balance").asDouble(), credit.get("value").asDouble(), 0.001);

    // the net worth: the two cancel out; before the loan both are 0
    JsonNode worth = call(auth, "GET", "/api/net-worth?from=" + first.minusMonths(3), null, 200);
    assertEquals(0, worth.get("today").get("total").decimalValue().compareTo(BigDecimal.ZERO), worth.get("today").toString());
    assertEquals(0, worth.get("points").get(0).get("debts").decimalValue().signum());
    double earlier = -worth.get("points").get(3).get("debts").asDouble();
    assertTrue(earlier > left, "more was left a few months ago: " + earlier + " > " + left);

    // FIRE: the credit is money that comes back, the loan is subtracted
    JsonNode facts = call(auth, "GET", "/api/fire", null, 200).get("facts");
    assertEquals(left, facts.get("liquidOtherAssets").asDouble(), 0.001);
    assertEquals(0, facts.get("investable").decimalValue().signum(), facts.toString());

    // the checks
    call(auth, "POST", "/api/assets/debts", "{\"name\":\"X\",\"currency\":\"EUR\",\"monthlyPayment\":100,\"principal\":1000}", 400);
    call(auth, "POST", "/api/assets/debts", "{\"name\":\"X\",\"currency\":\"EUR\",\"monthlyPayment\":100,\"principal\":1000,"
        + "\"firstPayment\":\"" + first + "\",\"payments\":0}", 400);
    call(auth, "POST", "/api/assets/others", "{\"name\":\"Y\",\"kind\":\"GOLD\",\"followsDebtId\":" + loan.get("id").asLong() + "}", 400);
    call(auth, "POST", "/api/assets/others", "{\"name\":\"Y\",\"kind\":\"RECEIVABLE\",\"followsDebtId\":999999}", 400);
  }
}
