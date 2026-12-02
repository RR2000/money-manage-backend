package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** An account in Norwegian crowns: in the net worth at the rate of the day, its euro next to it. Made-up rows. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class FxTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;
  @Autowired
  ManualMovements movements;
  @Autowired
  JdbcTemplate jdbc;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  private String register() throws Exception {
    String body = "{\"username\":\"fx" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode get(String auth, String path) throws Exception {
    return JSON.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  @Test
  void anAccountInAnotherCurrencyCountsInEuro() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    // 10 NOK for a euro from a year ago on
    jdbc.update("INSERT INTO public.fx_rate (currency, day, per_eur) VALUES ('NOK', ?, 10) ON CONFLICT DO NOTHING",
        java.sql.Date.valueOf(today.minusYears(1)));
    movements.add(auth, "[{\"account\":\"Konto prova\",\"datetime\":\"" + today.minusDays(10)
        + "T10:00:00\",\"description\":\"Lonn prova\",\"amount\":1000,\"fee\":0,\"currency\":\"NOK\"}]");
    mvc.perform(post("/api/banks/transactions/accounts/Konto prova/balance").header("Authorization", auth)
        .contentType(MediaType.APPLICATION_JSON).content("{\"amountToday\":1000}")).andExpect(status().isOk());

    JsonNode nw = get(auth, "/api/net-worth");
    assertEquals(100.0, nw.get("today").get("cash").asDouble(), 0.001, nw.get("today").toString());
    assertEquals(0, nw.get("excluded").get("accounts").asInt());
    JsonNode account = null;
    for (JsonNode a : get(auth, "/api/money-accounts")) {
      if (a.get("name").asString().equals("Konto prova")) {
        account = a;
      }
    }
    assertEquals("NOK", account.get("currency").asString());
    assertEquals(100.0, account.get("balanceEur").asDouble(), 0.001);
  }
}
