package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The reminder to import a new statement into an account fed by files. Made-up data only, days relative to today. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class AccountRemindersTests {

  private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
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
    String body = "{\"username\":\"u" + UUID.randomUUID().toString().substring(0, 8)
        + "\",\"password\":\"password123\",\"sampleData\":false}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    Matcher m = TOKEN.matcher(json);
    assertTrue(m.find());
    return "Bearer " + m.group(1);
  }

  /** a Revolut statement of one row {@code daysAgo} days ago, written into a new account */
  private void revolut(String auth, String account, int daysAgo) throws Exception {
    String day = LocalDate.now(AccountPages.ZONE).minusDays(daysAgo).toString();
    String csv = String.join("\n",
        "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance",
        "CARD_PAYMENT,Current," + day + " 10:00:00," + day + " 11:00:00,Negozio Esempio,-12.50,0.00,EUR,COMPLETED,100.00");
    mvc.perform(multipart("/api/imports/revolut/merge")
            .file(new MockMultipartFile("file", "revolut.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
            .param("newAccount", account).param("dryRun", "false").header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.added").value(1));
  }

  private JsonNode reminders(String auth) throws Exception {
    return JSON.readTree(mvc.perform(get("/api/money-accounts/reminders").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private static JsonNode of(JsonNode list, String account) {
    for (JsonNode r : list) {
      if (r.get("account").asString().equals(account)) {
        return r;
      }
    }
    return fail("no reminder for " + account + " in " + list);
  }

  @Test
  void anAccountFedByFilesIsDueAfterItsDaysAndTheReminderCanBeChangedOrSwitchedOff() throws Exception {
    String auth = register();
    revolut(auth, "Conto Esempio", 40);
    revolut(auth, "Conto Fresco", 3);
    revolut(auth, "Conto Chiuso", 400);

    JsonNode all = reminders(auth);
    assertEquals(3, all.size(), all.toString());
    JsonNode old = of(all, "Conto Esempio");
    assertTrue(old.get("enabled").asBoolean());
    assertTrue(old.get("automatic").asBoolean());
    assertEquals(30, old.get("days").asInt());
    assertEquals(40, old.get("daysSince").asInt());
    assertTrue(old.get("due").asBoolean());
    assertEquals("REVOLUT", old.get("kind").asString());
    assertEquals(AccountPages.idOf("Conto Esempio"), old.get("accountId").asString());
    assertFalse(of(all, "Conto Fresco").get("due").asBoolean());
    // silent for more than a year: off unless chosen
    JsonNode closed = of(all, "Conto Chiuso");
    assertFalse(closed.get("enabled").asBoolean());
    assertFalse(closed.get("due").asBoolean());

    String id = AccountPages.idOf("Conto Esempio");
    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true,\"days\":60}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.days").value(60))
        .andExpect(jsonPath("$.automatic").value(false)).andExpect(jsonPath("$.due").value(false));
    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.days").value(60)).andExpect(jsonPath("$.due").value(false));
    assertFalse(of(reminders(auth), "Conto Esempio").get("enabled").asBoolean());
    mvc.perform(put("/api/money-accounts/{id}/reminder", AccountPages.idOf("Conto Chiuso")).header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.due").value(true));

    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true,\"days\":0}"))
        .andExpect(status().isBadRequest());
    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"days\":10}"))
        .andExpect(status().isBadRequest());
    mvc.perform(put("/api/money-accounts/{id}/reminder", "000000000000").header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
        .andExpect(status().isNotFound());
    // another user sees none of them
    assertEquals(0, reminders(register()).size());

    // the account deleted, its choice goes with it: written again, it is back to the default
    mvc.perform(post("/api/money-accounts/delete").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Conto Esempio\",\"confirm\":\"Conto Esempio\"}")).andExpect(status().isOk());
    revolut(auth, "Conto Esempio", 40);
    assertTrue(of(reminders(auth), "Conto Esempio").get("automatic").asBoolean());
  }
}
