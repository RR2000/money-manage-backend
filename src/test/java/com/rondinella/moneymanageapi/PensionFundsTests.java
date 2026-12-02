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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Pension funds through the API: estimates, a statement over them, the net worth, the locked pot of FIRE. Made-up data. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class PensionFundsTests {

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
    String body = "{\"username\":\"pf" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode call(String auth, String method, String path, String body, int expected) throws Exception {
    var req = switch (method) {
      case "GET" -> get(path);
      case "POST" -> post(path);
      case "PUT" -> put(path);
      default -> delete(path);
    };
    req.header("Authorization", auth);
    if (body != null) {
      req.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    String out = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    return out.isEmpty() ? null : JSON.readTree(out);
  }

  private static BigDecimal dec(JsonNode n) {
    return n.decimalValue();
  }

  @Test
  void estimatesThenAStatementInTheNetWorthAndLockedForFire() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate first = today.minusMonths(3).withDayOfMonth(1).minusDays(1);
    JsonNode fund = call(auth, "POST", "/api/pension-funds",
        "{\"name\":\"Fondo pensione\",\"provider\":\"Banca Esempio\",\"monthlyContribution\":170}", 201);
    long id = fund.get("id").asLong();
    assertEquals("EUR", fund.get("currency").asString());
    assertTrue(fund.get("value").isNull());

    // three estimated months
    StringBuilder rows = new StringBuilder();
    for (int i = 0; i < 3; i++) {
      LocalDate day = first.plusMonths(i).withDayOfMonth(first.plusMonths(i).lengthOfMonth());
      rows.append(i == 0 ? "" : ",").append("{\"day\":\"").append(day).append("\",\"contributed\":")
          .append(150 * (i + 1)).append(",\"value\":").append(150 * (i + 1) + 5 * i).append('}');
    }
    JsonNode estimated = call(auth, "PUT", "/api/pension-funds/" + id + "/values",
        "{\"source\":\"ESTIMATE\",\"rows\":[" + rows + "]}", 200);
    assertEquals(3, estimated.get("rows").size());
    assertTrue(estimated.get("estimate").asBoolean());
    assertEquals(0, dec(estimated.get("value")).compareTo(new BigDecimal("460")));
    assertEquals(0, dec(estimated.get("growth")).compareTo(new BigDecimal("10")));

    // the statement of the last of those days wins over the estimate
    LocalDate last = first.plusMonths(2).withDayOfMonth(first.plusMonths(2).lengthOfMonth());
    JsonNode stated = call(auth, "PUT", "/api/pension-funds/" + id + "/values",
        "{\"source\":\"STATEMENT\",\"rows\":[{\"day\":\"" + last + "\",\"contributed\":450,\"value\":470}]}", 200);
    assertFalse(stated.get("estimate").asBoolean());
    assertEquals(0, dec(stated.get("value")).compareTo(new BigDecimal("470")));
    assertEquals(3, stated.get("rows").size());

    // in the net worth, as its own part of the total
    JsonNode worth = call(auth, "GET", "/api/net-worth", null, 200);
    JsonNode now = worth.get("today");
    assertEquals(0, dec(now.get("pension")).compareTo(new BigDecimal("470")), now.toString());
    assertEquals(0, dec(now.get("total")).compareTo(new BigDecimal("470")), now.toString());
    assertEquals(0, dec(worth.get("points").get(0).get("pension")).compareTo(new BigDecimal("150")),
        worth.get("points").toString());

    // FIRE: not investable, a pot opening at 67 (no state pension age set)
    JsonNode fire = call(auth, "GET", "/api/fire", null, 200).get("facts");
    assertEquals(0, dec(fire.get("investable")).signum());
    assertEquals(0, dec(fire.get("pensionFund").get("value")).compareTo(new BigDecimal("470")));
    assertEquals(67, fire.get("pensionFund").get("accessAge").asInt());
    assertFalse(fire.get("pensionFund").get("ageKnown").asBoolean());

    // the estimates removed: the statement stays
    JsonNode cleared = call(auth, "PUT", "/api/pension-funds/" + id + "/values", "{\"source\":\"ESTIMATE\",\"rows\":[]}", 200);
    assertEquals(1, cleared.get("rows").size());

    // the checks
    call(auth, "PUT", "/api/pension-funds/" + id, "{\"name\":\"Fondo\",\"accessAge\":40}", 400);
    call(auth, "PUT", "/api/pension-funds/" + id + "/values",
        "{\"source\":\"ESTIMATE\",\"rows\":[{\"day\":\"" + today.plusDays(1) + "\",\"value\":1}]}", 400);
    call(auth, "PUT", "/api/pension-funds/" + id + "/values",
        "{\"source\":\"ESTIMATE\",\"rows\":[{\"day\":\"" + today + "\",\"value\":-1}]}", 400);
    assertEquals(62, call(auth, "PUT", "/api/pension-funds/" + id, "{\"name\":\"Fondo\",\"accessAge\":62}", 200)
        .get("accessAge").asInt());
    call(auth, "DELETE", "/api/pension-funds/" + id, null, 204);
    assertEquals(0, call(auth, "GET", "/api/pension-funds", null, 200).size());
  }
}
