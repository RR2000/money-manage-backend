package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** A Revolut statement merged into an account through the API: dry run, missing rows added, nothing doubled. Made up. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class RevolutMergeImportTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String STATEMENT = String.join("\n",
      "Current Accounts Transaction Statements,,,,,,,",
      "Personal Account (EUR),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees",
      "\"Sep 2, 2021\",Distributore Esempio,Merchant,-€9.42,€90.58,€0.00,€0.00,€0.00",
      "\"Mar 1, 2026\",Negozio Esempio,Merchant,-€12.50,€500.00,€0.00,€0.00,€0.00",
      "Total,,,,,,,",
      "---------,,,,,,,",
      "Bills (EUR),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees",
      "\"Dec 28, 2023\",To pocket EUR Bills from EUR,Transfers,€450.00,€450.00,€0.00,€0.00,€0.00",
      "\"Jan 10, 2024\",To Condominio Esempio,Transfers,-€213.68,€236.32,€0.00,€0.00,€0.00");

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
    String body = "{\"username\":\"rm" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode merge(String auth, String accountParam, String value, String product, boolean dryRun, int expected)
      throws Exception {
    var req = multipart("/api/imports/revolut/merge")
        .file(new MockMultipartFile("file", "statement.csv", "text/csv", STATEMENT.getBytes(StandardCharsets.UTF_8)))
        .param(accountParam, value).param("dryRun", String.valueOf(dryRun)).header("Authorization", auth);
    if (product != null) {
      req.param("product", product);
    }
    String out = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    return JSON.readTree(out);
  }

  @Test
  void onlyTheMissingRowsAreAddedNothingTwice() throws Exception {
    String auth = register();
    movements.add(auth, "[{\"account\":\"Revolut\",\"datetime\":\"2026-03-02T08:00:00\",\"description\":\"NEGOZIO ESEMPIO MILANO\","
        + "\"amount\":-12.50,\"fee\":0,\"currency\":\"EUR\"}]");
    mvc.perform(post("/api/banks/transactions/accounts/Revolut/balance").header("Authorization", auth)
        .contentType(MediaType.APPLICATION_JSON).content("{\"amountToday\":500}")).andExpect(status().isOk());
    String id = AccountPages.idOf("Revolut");

    JsonNode dry = merge(auth, "accountId", id, null, true, 200);
    assertEquals("Personal Account (EUR)", dry.get("product").asString());
    assertEquals(1, dry.get("matched").asInt());
    assertEquals(1, dry.get("fresh").asInt());
    assertEquals(0, dry.get("added").asInt());
    assertEquals("2021-09-02", dry.get("firstFresh").asString());
    assertEquals(2, dry.get("products").get("Bills (EUR)").asInt());

    JsonNode done = merge(auth, "accountId", id, null, false, 200);
    assertEquals(1, done.get("added").asInt());
    // again: everything is there now
    JsonNode again = merge(auth, "accountId", id, null, true, 200);
    assertEquals(2, again.get("matched").asInt());
    assertEquals(0, again.get("fresh").asInt());

    // a pocket into a new account, its balance from the file
    JsonNode bills = merge(auth, "newAccount", "Revolut Bills", "Bills (EUR)", false, 200);
    assertEquals(2, bills.get("added").asInt());
    JsonNode page = JSON.readTree(mvc.perform(get("/api/money-accounts/" + AccountPages.idOf("Revolut Bills"))
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(236.32, page.get("balance").asDouble(), 0.001);
    merge(auth, "newAccount", "Revolut Bills", "Bills (EUR)", true, 409);
    merge(auth, "accountId", "000000000000", null, true, 400);
  }
}
