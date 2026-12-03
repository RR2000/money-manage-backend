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

/**
 * Derived savings accounts end to end: a savings pocket rebuilt from the transfers of its source account (opening,
 * mirrors, estimated interest, real balance), the transfers counted as internal, the rebuild when the source changes,
 * the checks, and nothing seen by another user. Made-up data only.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class DerivedAccountsTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SOURCE = "Revolut";
  private static final String SAVINGS = "Revolut deposit";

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
    String body = "{\"username\":\"der" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode get(String auth, String path) throws Exception {
    return JSON.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private JsonNode send(String auth, String method, String path, String body, int expected) throws Exception {
    var req = switch (method) {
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

  /** the source account's movements and its balance today (the balances are rebuilt: the derived ones too) */
  private void source(String auth, String rows, String today) throws Exception {
    movements.add(auth, rows);
    send(auth, "POST", "/api/banks/transactions/accounts/" + SOURCE + "/balance", "{\"amountToday\":" + today + "}", 200);
  }

  private static String row(LocalDate day, String description, String amount) {
    return "{\"account\":\"" + SOURCE + "\",\"datetime\":\"" + day + "T10:00:00\",\"description\":\"" + description
        + "\",\"amount\":" + amount + ",\"fee\":0,\"currency\":\"EUR\"}";
  }

  private static BigDecimal dec(JsonNode n) {
    return new BigDecimal(n.asString());
  }

  private JsonNode page(String auth, String account) throws Exception {
    return send(auth, "POST", "/api/money-accounts/" + AccountPages.idOf(account) + "/movements", "{\"limit\":200}", 200);
  }

  @Test
  void aSavingsPocketIsRebuiltFromTheTransfersOfItsSource() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate start = today.minusMonths(3).withDayOfMonth(1);
    source(auth, "[" + row(start.plusDays(4), "Salary", "2000") + ","
        + row(start.plusDays(9), "To EUR Savings", "-500") + ","
        + row(start.plusDays(11), "Coffee", "-3") + ","
        + row(start.plusMonths(1).plusDays(2), "From EUR Savings", "100") + ","
        + row(today, "To EUR Savings", "-50") + ","
        + row(today, "Groceries", "-20") + "]", "1427");
    long uncategorizedBefore = get(auth, "/api/categories").get("uncategorized").asLong();

    JsonNode created = send(auth, "POST", "/api/derived-accounts", "{\"name\":\"" + SAVINGS + "\",\"sourceAccount\":\""
        + SOURCE + "\",\"patterns\":[\"EUR Savings\"],\"annualRate\":2.4,\"openingBalance\":1000,\"openingDate\":\""
        + start + "\"}", 201);
    long id = created.get("id").asLong();
    assertEquals(3, created.get("transfers").asLong());
    assertEquals("EUR", created.get("currency").asString());

    // the rows: opening, mirrors with the opposite sign, interest estimated at the end of every complete month
    JsonNode items = page(auth, SAVINGS).get("items");
    BigDecimal sum = BigDecimal.ZERO;
    int interest = 0;
    int mirrors = 0;
    for (JsonNode m : items) {
      sum = sum.add(dec(m.get("amount")));
      String kind = m.get("derivedKind").asString();
      assertEquals("DERIVED", m.get("source").asString());
      if (kind.equals("INTEREST")) {
        interest++;
        assertEquals("Interest (estimated)", m.get("description").asString());
        assertTrue(dec(m.get("amount")).signum() > 0);
      } else if (kind.equals("MIRROR")) {
        mirrors++;
        assertTrue(m.get("internalTransfer").asBoolean());
      }
    }
    assertEquals(3, mirrors);
    assertEquals(3, interest, "three complete months since the opening");
    BigDecimal balance = dec(get(auth, "/api/derived-accounts").get(0).get("balance"));
    assertEquals(0, sum.compareTo(balance), "the balance is the sum of the rows");
    assertTrue(balance.compareTo(new BigDecimal("1450")) > 0 && balance.compareTo(new BigDecimal("1500")) < 0, balance.toString());

    // in the money accounts and in the net worth like any account
    JsonNode accounts = get(auth, "/api/money-accounts");
    boolean found = false;
    for (JsonNode a : accounts) {
      if (a.get("name").asString().equals(SAVINGS)) {
        found = true;
        assertTrue(a.get("derived").asBoolean());
      }
    }
    assertTrue(found);

    // the source's transfers are internal: not money out of this month, no category needed
    JsonNode detail = get(auth, "/api/money-accounts/" + AccountPages.idOf(SOURCE));
    assertEquals(0, dec(detail.get("monthOut")).compareTo(new BigDecimal("-20")), detail.toString());
    // "To/From EUR Savings" were transfers already before (a savings pocket as the other side): salary, coffee and
    // groceries are the movements without a category, before and after
    long uncategorizedAfter = get(auth, "/api/categories").get("uncategorized").asLong();
    assertEquals(3, uncategorizedBefore);
    assertEquals(uncategorizedBefore, uncategorizedAfter);

    // the real balance today: a correction brings the balance to it
    JsonNode corrected = send(auth, "POST", "/api/derived-accounts/" + id + "/balance",
        "{\"day\":\"" + today + "\",\"balance\":1600.5}", 200);
    assertEquals(0, dec(corrected.get("balance")).compareTo(new BigDecimal("1600.5")));
    assertEquals(1, corrected.get("realBalances").size());

    // a new transfer in the source: the derived account follows at the next rebuild of the source
    source(auth, "[" + row(today, "To EUR Savings again", "-25") + "]", "1402");
    JsonNode after = get(auth, "/api/derived-accounts").get(0);
    assertEquals(4, after.get("transfers").asLong());
    assertEquals(0, dec(after.get("balance")).compareTo(new BigDecimal("1600.5")), "the real balance of today holds");

    // in the net worth: in the cash, and apart as savings (the composition chart)
    JsonNode worth = get(auth, "/api/net-worth?from=" + start).get("today");
    assertEquals(0, dec(worth.get("savings")).compareTo(new BigDecimal("1600.5")), worth.toString());
    assertEquals(0, dec(worth.get("cash")).compareTo(new BigDecimal("3002.5")), "1402 + 1600.5: " + worth);
    assertEquals(0, dec(worth.get("credits")).signum());

    // the source of a derived account and the derived one are not deleted as money accounts
    send(auth, "POST", "/api/money-accounts/delete", "{\"name\":\"" + SOURCE + "\",\"confirm\":\"" + SOURCE + "\"}", 409);
    send(auth, "POST", "/api/money-accounts/delete", "{\"name\":\"" + SAVINGS + "\",\"confirm\":\"" + SAVINGS + "\"}", 409);

    // removed: its rows go; the transfers stay transfers, since their other side is a savings pocket (Transfers)
    send(auth, "DELETE", "/api/derived-accounts/" + id, null, 204);
    assertEquals(0, get(auth, "/api/derived-accounts").size());
    for (JsonNode a : get(auth, "/api/money-accounts")) {
      assertFalse(a.get("name").asString().equals(SAVINGS));
    }
    JsonNode back = get(auth, "/api/money-accounts/" + AccountPages.idOf(SOURCE));
    assertEquals(0, dec(back.get("monthOut")).compareTo(new BigDecimal("-20")), back.toString());
    assertEquals(uncategorizedBefore, get(auth, "/api/categories").get("uncategorized").asLong());
  }

  @Test
  void theChecksAndTheOtherUsers() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    source(auth, "[" + row(today.minusDays(3), "To EUR Savings", "-10") + "]", "90");
    String base = "\"sourceAccount\":\"" + SOURCE + "\",\"patterns\":[\"EUR Savings\"]";
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\",\"sourceAccount\":\"Nowhere\",\"patterns\":[\"x x\"]}",
        400);
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"" + SOURCE + "\"," + base + "}", 400);
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\",\"sourceAccount\":\"" + SOURCE
        + "\",\"patterns\":[]}", 400);
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\"," + base + ",\"annualRate\":25}", 400);
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\"," + base + ",\"openingBalance\":10}", 400);
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\"," + base + ",\"openingBalance\":10,"
        + "\"openingDate\":\"" + today.plusDays(1) + "\"}", 400);
    JsonNode pocket = send(auth, "POST", "/api/derived-accounts", "{\"name\":\"Pocket\"," + base + "}", 201);
    assertEquals(0, dec(pocket.get("balance")).compareTo(BigDecimal.TEN));
    send(auth, "POST", "/api/derived-accounts", "{\"name\":\"pocket\"," + base + "}", 409);
    send(auth, "POST", "/api/derived-accounts/" + pocket.get("id").asLong() + "/balance",
        "{\"day\":\"" + today.plusDays(1) + "\",\"balance\":5}", 400);

    String other = register();
    assertEquals(0, get(other, "/api/derived-accounts").size());
    send(other, "DELETE", "/api/derived-accounts/" + pocket.get("id").asLong(), null, 404);
  }

  @Test
  void theRealInterestOfAStatementStaysAndCounts() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate start = today.minusMonths(2).withDayOfMonth(1);
    source(auth, "[" + row(start.plusDays(3), "To EUR Savings", "-500") + "]", "100");
    JsonNode created = send(auth, "POST", "/api/derived-accounts", "{\"name\":\"" + SAVINGS + "\",\"sourceAccount\":\""
        + SOURCE + "\",\"patterns\":[\"EUR Savings\"],\"annualRate\":0,\"openingBalance\":1000,\"openingDate\":\""
        + start + "\"}", 201);
    long id = created.get("id").asLong();
    assertEquals(0, dec(created.get("balance")).compareTo(new BigDecimal("1500")));

    // the interest section of the statement merged into the derived account: two days of net interest
    java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("M/d/yy");
    String csv = String.join("\n",
        "Instant Access Savings  (EUR),,,,,,,",
        "Transaction statement (only interest received),,,,,,,",
        "Date,Description,Gross rate,Gross interest,Taxes withheld,Other taxes,Fees,Net interest",
        start.plusDays(5).format(f) + ",\"Net Interest Paid to 'Savings Esempio'\",2%,€0.47,€0.12,€0.00,€0.00,€0.35",
        start.plusDays(6).format(f) + ",\"Net Interest Paid to 'Savings Esempio'\",2%,€0.20,€0.05,€0.00,€0.00,€0.15");
    String merged = mvc.perform(multipart("/api/imports/revolut/merge")
            .file(new org.springframework.mock.web.MockMultipartFile("file", "statement.csv", "text/csv",
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .param("account", SAVINGS).param("product", "Instant Access Savings (EUR)").param("dryRun", "false")
            .header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertEquals(2, JSON.readTree(merged).get("added").asInt());

    // a rebuild (a change of the account, a sync of the source): the interest rows stay and count
    JsonNode rebuilt = send(auth, "PUT", "/api/derived-accounts/" + id, "{\"name\":\"" + SAVINGS + "\",\"sourceAccount\":\""
        + SOURCE + "\",\"patterns\":[\"EUR Savings\"],\"annualRate\":0,\"openingBalance\":1000,\"openingDate\":\""
        + start + "\"}", 200);
    assertEquals(0, dec(rebuilt.get("balance")).compareTo(new BigDecimal("1500.50")), rebuilt.toString());
    JsonNode items = page(auth, SAVINGS).get("items");
    BigDecimal sum = BigDecimal.ZERO;
    int fromFile = 0;
    for (JsonNode m : items) {
      sum = sum.add(dec(m.get("amount")));
      if (!m.get("source").asString().equals("DERIVED")) {
        fromFile++;
      }
    }
    assertEquals(2, fromFile);
    assertEquals(0, sum.compareTo(new BigDecimal("1500.50")), "the balance is the sum of all the rows");

    // a real balance: the correction sees the real interest too
    JsonNode real = send(auth, "POST", "/api/derived-accounts/" + id + "/balance",
        "{\"day\":\"" + today + "\",\"balance\":1500.5}", 200);
    assertEquals(0, dec(real.get("balance")).compareTo(new BigDecimal("1500.50")));
    for (JsonNode m : page(auth, SAVINGS).get("items")) {
      assertFalse(m.has("derivedKind") && "CORRECTION".equals(m.get("derivedKind").asString()), "no correction needed");
    }
  }
}
