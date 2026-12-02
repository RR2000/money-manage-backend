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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Transfers through the API: found as the movements arrive, out of the spending, shown and filtered, a choice by hand,
 * a rule of the user. Made-up people and amounts only.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class TransfersTests {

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
    String body = "{\"username\":\"tr" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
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

  private static String row(String account, LocalDate day, String description, String amount) {
    return "{\"account\":\"" + account + "\",\"datetime\":\"" + day + "T10:00:00\",\"description\":\"" + description
        + "\",\"amount\":" + amount + ",\"fee\":0,\"currency\":\"EUR\"}";
  }

  private JsonNode find(String auth, String description) throws Exception {
    for (JsonNode m : call(auth, "POST", "/api/money-accounts/movements", "{\"limit\":200}", 200).get("items")) {
      if (m.get("description").asString().equals(description)) {
        return m;
      }
    }
    throw new AssertionError("not found: " + description);
  }

  @Test
  void transfersAreFoundShownAndChosen() throws Exception {
    String auth = register();
    LocalDate d = LocalDate.now(AccountPages.ZONE).minusDays(20);
    movements.add(auth, "[" + String.join(",",
        row("Revolut", d, "Sent from Revolut To Mario Esempio", "-100"),
        row("Revolut", d.plusDays(1), "To Instant Access Savings", "-400"),
        row("Revolut", d.plusDays(2), "Mario Esempio To Stichting Degiro", "-1000"),
        row("Revolut", d.plusDays(3), "Satispay app top-up Satispay Europe S.A.", "-50"),
        row("Revolut", d.plusDays(4), "Supermercato Centrale", "-62.40"),
        row("Revolut", d.plusDays(5), "Cena To Mario Esempio", "-25")) + "]");
    movements.add(auth, "[" + String.join(",",
        row("Banca Esempio", d, "ACCR BON ISTANT Sent from Revolut Bonifico a Vostro favore disposto da: MITT.: Mario "
            + "Esempio BENEF.: MARIO ESEMPIO", "100"),
        row("Banca Esempio", d.plusDays(6), "Bonifico a Vostro favore disposto da: MITT.: Mario Esempio", "25")) + "]");
    // as after an import: the balance of today, and with it the detection (AccountBalancesChanged)
    call(auth, "POST", "/api/banks/transactions/accounts/Revolut/balance", "{\"amountToday\":500}", 200);

    // found as the movements arrived
    JsonNode overview = call(auth, "GET", "/api/transfers", null, 200);
    assertEquals(1, overview.get("investment").asLong());
    assertEquals(5, overview.get("own").asLong(), overview.toString());
    assertEquals("mario esempio", overview.get("ownNames").get(0).asString());
    JsonNode degiro = find(auth, "Mario Esempio To Stichting Degiro");
    assertTrue(degiro.get("internalTransfer").asBoolean());
    assertEquals("INVESTMENT", degiro.get("transferKind").asString());
    assertEquals("BROKER", degiro.get("transferReason").asString());
    assertEquals("PAIR", find(auth, "Sent from Revolut To Mario Esempio").get("transferReason").asString());
    assertEquals("SAVINGS", find(auth, "To Instant Access Savings").get("transferReason").asString());
    assertFalse(find(auth, "Supermercato Centrale").get("internalTransfer").asBoolean());

    // the filter
    assertEquals(6, call(auth, "POST", "/api/money-accounts/movements", "{\"transfers\":\"ONLY\"}", 200).get("items").size());
    assertEquals(2, call(auth, "POST", "/api/money-accounts/movements", "{\"transfers\":\"NONE\"}", 200).get("items").size());

    // by hand: "Cena To Mario Esempio" was money for a dinner, not a transfer; the detection keeps the choice
    long dinner = find(auth, "Cena To Mario Esempio").get("id").asLong();
    JsonNode chosen = call(auth, "PUT", "/api/movements/" + dinner + "/transfer", "{\"kind\":\"NONE\"}", 200);
    assertFalse(chosen.get("internalTransfer").asBoolean());
    assertTrue(chosen.get("transferByHand").asBoolean());
    call(auth, "POST", "/api/transfers/detect", null, 200);
    assertFalse(find(auth, "Cena To Mario Esempio").get("internalTransfer").asBoolean());
    call(auth, "PUT", "/api/movements/" + dinner + "/transfer", "{\"kind\":\"AUTO\"}", 200);
    assertTrue(find(auth, "Cena To Mario Esempio").get("internalTransfer").asBoolean());
    call(auth, "PUT", "/api/movements/" + dinner + "/transfer", "{\"kind\":\"SOMETIMES\"}", 400);

    // a rule: the wallet top-ups are money of his own
    JsonNode withRule = call(auth, "POST", "/api/transfers/rules",
        "{\"pattern\":\"Satispay\",\"match\":\"TEXT\",\"kind\":\"OWN\"}", 200);
    assertEquals(1, withRule.get("rules").size());
    assertEquals("RULE", find(auth, "Satispay app top-up Satispay Europe S.A.").get("transferReason").asString());
    call(auth, "POST", "/api/transfers/rules", "{\"pattern\":\"satispay\",\"match\":\"TEXT\",\"kind\":\"NONE\"}", 409);
    call(auth, "POST", "/api/transfers/rules", "{\"pattern\":\"x\",\"match\":\"TEXT\",\"kind\":\"OWN\"}", 400);
    long ruleId = withRule.get("rules").get(0).get("id").asLong();
    assertEquals(0, call(auth, "DELETE", "/api/transfers/rules/" + ruleId, null, 200).get("rules").size());
    assertFalse(find(auth, "Satispay app top-up Satispay Europe S.A.").get("internalTransfer").asBoolean());

    // out of the spending: only the supermarket and the wallet are variable spending for FIRE
    JsonNode fire = call(auth, "GET", "/api/fire", null, 200);
    assertEquals(0, fire.get("facts").get("variableYearly").decimalValue()
        .compareTo(new java.math.BigDecimal("112.40")), fire.get("facts").toString());
  }
}
