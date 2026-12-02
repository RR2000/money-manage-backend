package com.rondinella.moneymanageapi;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** FIRE end to end on the sample data: the facts, the FI dates, the settings saved, the what-if, the checks. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class FireTests {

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
    String body = "{\"username\":\"fire" + UUID.randomUUID().toString().substring(0, 8)
        + "\",\"password\":\"password123\",\"sampleData\":true}";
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
  void theFiDatesFromTheSampleData() throws Exception {
    String auth = register();
    JsonNode a = call(auth, "GET", "/api/fire", null, 200);
    JsonNode facts = a.get("facts");
    assertTrue(new BigDecimal(facts.get("computedExpenses").asString()).signum() > 0, facts.toString());
    assertTrue(new BigDecimal(facts.get("investable").asString()).signum() > 0);
    assertEquals(12, facts.get("months").asInt());
    JsonNode result = a.get("result");
    assertEquals(3, result.get("scenarios").size());
    assertEquals(3, result.get("fiNumbers").size());
    assertTrue(result.get("scenarios").get(1).get("age").isNull(), "no birth date yet: no age");

    // settings saved: the age appears; the expected expenses replace the computed ones
    JsonNode saved = call(auth, "PUT", "/api/fire/settings", "{\"birthDate\":\"2000-04-15\",\"expectedExpenses\":18000,"
        + "\"withdrawalRate\":3.5,\"monthlySaving\":1200}", 200);
    assertEquals(0, new BigDecimal("18000.00").compareTo(new BigDecimal(saved.get("result").get("expenses").asString())));
    // 18000 / 3.5% = 514285.71, more with the tax on the gain share of the sample funds
    assertTrue(new BigDecimal(saved.get("result").get("fiNumber").asString()).compareTo(new BigDecimal("514285.71")) >= 0);
    JsonNode base = saved.get("result").get("scenarios").get(1);
    assertTrue(base.get("fiMonth").isNull() || base.get("age").asInt() > 26, base.toString());
    assertEquals("2000-04-15", call(auth, "GET", "/api/fire", null, 200).get("settings").get("birthDate").asString());

    // what if: not saved
    JsonNode preview = call(auth, "POST", "/api/fire/preview", "{\"expectedExpenses\":9000}", 200);
    assertEquals(0, new BigDecimal("9000").compareTo(new BigDecimal(preview.get("result").get("expenses").asString())));
    assertEquals(0, new BigDecimal("18000").compareTo(
        new BigDecimal(call(auth, "GET", "/api/fire", null, 200).get("result").get("expenses").asString())));

    // the checks
    call(auth, "PUT", "/api/fire/settings", "{\"birthDate\":\"2999-01-01\"}", 400);
    call(auth, "PUT", "/api/fire/settings", "{\"withdrawalRate\":0.5}", 400);
    call(auth, "PUT", "/api/fire/settings", "{\"ratePrudent\":6,\"rateBase\":4}", 400);
    call(auth, "PUT", "/api/fire/settings", "{\"months\":7}", 400);
    call(auth, "PUT", "/api/fire/settings", "{\"pensionMonthly\":900}", 400);
  }
}
