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

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Fixed costs from the payments made: suggestions from synthetic movements, "add as fixed cost", "ignore", and a fixed
 * cost from one movement with its cadence given by hand. Made-up data only.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class FixedCostSuggestionsTests {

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
    String body = "{\"username\":\"fc" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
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

  private static String row(LocalDate day, String description, String amount) {
    return "{\"account\":\"Conto\",\"datetime\":\"" + day + "T09:00:00\",\"description\":\"" + description
        + "\",\"amount\":" + amount + ",\"fee\":0,\"currency\":\"EUR\"}";
  }

  @Test
  void suggestionsBecomeFixedCostsOrGoAway() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    StringBuilder rows = new StringBuilder("[");
    for (int m = 1; m <= 6; m++) {
      rows.append(row(today.minusMonths(m).withDayOfMonth(3), "SDD MUSICBOX streaming " + m, "-9.99")).append(',');
      rows.append(row(today.minusMonths(m).withDayOfMonth(10), "Canone FIBRA casa " + (100 + m), "-29.90")).append(',');
    }
    rows.append(row(today.minusDays(5), "Pizzeria", "-30")).append(']');
    movements.add(auth, rows.toString());

    JsonNode s = call(auth, "GET", "/api/fixed-costs/suggestions", null, 200);
    assertEquals(2, s.size(), s.toString());
    JsonNode fibra = s.get(0).get("name").asString().contains("Fibra") ? s.get(0) : s.get(1);
    JsonNode music = fibra == s.get(0) ? s.get(1) : s.get(0);
    assertEquals("MONTHLY", fibra.get("cadence").asString());
    assertEquals(6, fibra.get("payments").asInt());
    assertEquals("canone fibra casa", fibra.get("pattern").asString());

    // add as fixed cost: a fixed category with a rule; its movements get the category, the costs page counts them
    JsonNode accepted = call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"Internet\",\"pattern\":\""
        + fibra.get("pattern").asString() + "\",\"accountId\":\"" + fibra.get("accountId").asString() + "\"}", 201);
    assertEquals(6, accepted.get("categorized").asInt());
    JsonNode costs = call(auth, "GET", "/api/fixed-costs?months=12", null, 200);
    assertEquals("Internet", costs.get("categories").get(0).get("name").asString());
    assertEquals("MONTHLY", costs.get("upcoming").get(0).get("cadence").asString());

    // ignore: gone, also after a new payment; brought back on request
    call(auth, "POST", "/api/fixed-costs/suggestions/ignore", "{\"key\":\"" + music.get("key").asString()
        + "\",\"accountId\":\"" + music.get("accountId").asString() + "\"}", 204);
    assertEquals(0, call(auth, "GET", "/api/fixed-costs/suggestions", null, 200).size());
    assertEquals(1, call(auth, "DELETE", "/api/fixed-costs/suggestions/ignore", null, 200).get("restored").asInt());
    assertEquals(1, call(auth, "GET", "/api/fixed-costs/suggestions", null, 200).size());

    // from one movement, a yearly cost: its cadence given by hand, the next date expected a year after
    movements.add(auth, "[" + row(today.minusMonths(2), "Tassa RIFIUTI comune", "-180") + "]");
    JsonNode yearly = call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"Immondizia\",\"pattern\":\"tassa rifiuti\","
        + "\"cadence\":\"ANNUAL\"}", 201);
    assertEquals(1, yearly.get("categorized").asInt());
    boolean found = false;
    for (JsonNode u : call(auth, "GET", "/api/fixed-costs?months=12", null, 200).get("upcoming")) {
      if (u.get("category").asString().equals("Immondizia")) {
        found = true;
        assertEquals("ANNUAL", u.get("cadence").asString());
        assertEquals(today.minusMonths(2).plusYears(1).toString(), u.get("expectedOn").asString());
      }
    }
    assertTrue(found);

    // the checks
    call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"\",\"pattern\":\"x y z\"}", 400);
    call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"A\",\"pattern\":\"\"}", 400);
    call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"A\",\"pattern\":\"abc\",\"accountId\":\"nope\"}", 400);
    call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"A\",\"pattern\":\"abc\",\"cadence\":\"UNKNOWN\"}", 400);
    call(auth, "POST", "/api/fixed-costs/suggestions/ignore", "{\"key\":\"\",\"accountId\":\"x\"}", 400);
  }

  @Test
  void addingTakesThePaymentsFromALessPreciseRuleButNeverAChoiceByHand() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    long bills = call(auth, "POST", "/api/categories", "{\"name\":\"Varie\"}", 201).get("id").asLong();
    long other = call(auth, "POST", "/api/categories", "{\"name\":\"Altro\"}", 201).get("id").asLong();
    call(auth, "POST", "/api/categories/rules", "{\"categoryId\":" + bills + ",\"pattern\":\"canone\"}", 201);
    StringBuilder rows = new StringBuilder("[");
    for (int m = 1; m <= 6; m++) {
      rows.append(row(today.minusMonths(m).withDayOfMonth(10), "Canone FIBRA casa " + (100 + m), "-29.90"))
          .append(m < 6 ? "," : "]");
    }
    movements.add(auth, rows.toString());
    // one of them given another category by hand
    JsonNode items = call(auth, "POST", "/api/money-accounts/" + AccountPages.idOf("Conto") + "/movements", "{}", 200)
        .get("items");
    long byHand = items.get(0).get("id").asLong();
    call(auth, "PUT", "/api/movements/" + byHand + "/category", "{\"categoryId\":" + other + "}", 200);

    // in a category that is not fixed: still a suggestion
    JsonNode s = call(auth, "GET", "/api/fixed-costs/suggestions", null, 200);
    assertEquals(1, s.size(), s.toString());
    JsonNode accepted = call(auth, "POST", "/api/fixed-costs/accept", "{\"name\":\"Internet\",\"pattern\":\""
        + s.get(0).get("pattern").asString() + "\"}", 201);
    assertEquals(5, accepted.get("categorized").asInt(), "the five the rule \"canone\" had, not the one by hand");
    // gone from the suggestions, the one by hand too: the rule of a fixed category covers it
    assertEquals(0, call(auth, "GET", "/api/fixed-costs/suggestions", null, 200).size());
    boolean kept = false;
    for (JsonNode m : call(auth, "POST", "/api/money-accounts/movements", "{}", 200).get("items")) {
      if (m.get("id").asLong() == byHand) {
        kept = true;
        assertEquals("Altro", m.get("category").asString());
      }
    }
    assertTrue(kept);
  }
}
