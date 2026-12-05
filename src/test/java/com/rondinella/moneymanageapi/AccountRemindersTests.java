package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The reminder to import a new statement into an account fed by files. Made-up data only, days relative to today. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class AccountRemindersTests {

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
    String name = "rm" + UUID.randomUUID().toString().substring(0, 8);
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + name + "\",\"password\":\"password123\",\"sampleData\":false}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    long id = jdbc.queryForObject("SELECT id FROM public.users WHERE username = ?", Long.class, name);
    return new Account("Bearer " + JSON.readTree(json).get("token").asString(), "u" + id);
  }

  private static String day(int daysAgo) {
    return LocalDate.now(AccountPages.ZONE).minusDays(daysAgo).toString();
  }

  /** a Revolut statement of one row {@code daysAgo} days ago, imported {@code importedDaysAgo} days ago */
  private void revolut(Account a, String account, int daysAgo, int importedDaysAgo) throws Exception {
    String csv = String.join("\n",
        "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance",
        "CARD_PAYMENT,Current," + day(daysAgo) + " 10:00:00," + day(daysAgo) + " 11:00:00,Negozio Esempio,-12.50,0.00,EUR,COMPLETED,100.00");
    boolean fresh = jdbc.queryForObject("SELECT count(*) FROM " + a.schema() + ".bank_transaction WHERE account = ?",
        Integer.class, account) == 0;
    mvc.perform(multipart("/api/imports/revolut/merge")
            .file(new MockMultipartFile("file", "revolut.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
            .param(fresh ? "newAccount" : "account", account).param("dryRun", "false").header("Authorization", a.auth()))
        .andExpect(status().isOk());
    // the entry of the history is written after the commit: when it is there, it is moved back in time
    jdbc.update("UPDATE " + a.schema() + ".import_log SET at = now() - (? * interval '1 day') WHERE account = ?",
        importedDaysAgo, account);
  }

  private JsonNode reminders(Account a) throws Exception {
    return JSON.readTree(mvc.perform(get("/api/money-accounts/reminders").header("Authorization", a.auth()))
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

  private void choose(Account a, String account, String body, int status) throws Exception {
    mvc.perform(put("/api/money-accounts/{id}/reminder", AccountPages.idOf(account)).header("Authorization", a.auth())
        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is(status));
  }

  @Test
  void anAccountFedByFilesIsDueAfterItsDaysAndTheReminderCanBeChangedOrSwitchedOff() throws Exception {
    Account a = register();
    revolut(a, "Conto Esempio", 45, 40);
    revolut(a, "Conto Fresco", 3, 3);
    revolut(a, "Conto Chiuso", 400, 400);

    JsonNode all = reminders(a);
    assertEquals(3, all.size(), all.toString());
    JsonNode old = of(all, "Conto Esempio");
    assertTrue(old.get("enabled").asBoolean());
    assertTrue(old.get("automatic").asBoolean());
    assertEquals(30, old.get("days").asInt());
    assertEquals(day(45), old.get("lastDate").asString());
    assertEquals(day(40), old.get("lastImport").asString());
    // the later of the newest movement and the latest import
    assertEquals(day(40), old.get("since").asString());
    assertEquals(40, old.get("daysSince").asInt());
    assertTrue(old.get("due").asBoolean());
    assertEquals("REVOLUT", old.get("kind").asString());
    assertEquals(AccountPages.idOf("Conto Esempio"), old.get("accountId").asString());
    assertFalse(of(all, "Conto Fresco").get("due").asBoolean());
    // silent for more than a year: off unless chosen
    JsonNode closed = of(all, "Conto Chiuso");
    assertFalse(closed.get("enabled").asBoolean());
    assertFalse(closed.get("due").asBoolean());

    // a movement typed by hand does not bring it up to date
    jdbc.update("INSERT INTO " + a.schema() + ".bank_transaction (account, datetime, description, amount, fee, currency, source) "
        + "VALUES ('Conto Esempio', now(), 'A mano', -5, 0, 'EUR', 'MANUAL')");
    assertTrue(of(reminders(a), "Conto Esempio").get("due").asBoolean());
    // a statement with nothing new does, as of the day it is imported
    revolut(a, "Conto Esempio", 45, 0);
    JsonNode again = of(reminders(a), "Conto Esempio");
    assertFalse(again.get("due").asBoolean());
    assertEquals(day(0), again.get("since").asString());
    assertEquals(day(45), again.get("lastDate").asString());

    String id = AccountPages.idOf("Conto Esempio");
    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", a.auth())
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true,\"days\":60}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.days").value(60))
        .andExpect(jsonPath("$.automatic").value(false)).andExpect(jsonPath("$.due").value(false));
    mvc.perform(put("/api/money-accounts/{id}/reminder", id).header("Authorization", a.auth())
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.days").value(60)).andExpect(jsonPath("$.due").value(false));
    assertFalse(of(reminders(a), "Conto Esempio").get("enabled").asBoolean());
    mvc.perform(put("/api/money-accounts/{id}/reminder", AccountPages.idOf("Conto Chiuso")).header("Authorization", a.auth())
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.due").value(true));

    choose(a, "Conto Esempio", "{\"enabled\":true,\"days\":0}", 400);
    choose(a, "Conto Esempio", "{\"enabled\":true,\"days\":366}", 400);
    choose(a, "Conto Esempio", "{\"days\":10}", 400);
    // an account with movements typed by hand only is not fed by files
    jdbc.update("INSERT INTO " + a.schema() + ".bank_transaction (account, datetime, description, amount, fee, currency, source) "
        + "VALUES ('Contanti', now(), 'A mano', -5, 0, 'EUR', 'MANUAL')");
    choose(a, "Contanti", "{\"enabled\":true}", 409);
    assertEquals(3, reminders(a).size());
    mvc.perform(put("/api/money-accounts/{id}/reminder", "000000000000").header("Authorization", a.auth())
            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
        .andExpect(status().isNotFound());
    // another user sees none of them
    assertEquals(0, reminders(register()).size());

    // the account deleted, its choice goes with it: written again, it is back to the default
    mvc.perform(post("/api/money-accounts/delete").header("Authorization", a.auth()).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Conto Esempio\",\"confirm\":\"Conto Esempio\"}")).andExpect(status().isOk());
    revolut(a, "Conto Esempio", 45, 40);
    assertTrue(of(reminders(a), "Conto Esempio").get("automatic").asBoolean());
  }
}
