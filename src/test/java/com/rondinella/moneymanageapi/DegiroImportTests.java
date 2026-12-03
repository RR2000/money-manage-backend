package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.brokertransactions.DegiroFiles;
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
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Degiro files imported twice, in two languages, over rows imported before the order id: never doubled. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class DegiroImportTests {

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
    String name = "d" + UUID.randomUUID().toString().substring(0, 8);
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + name + "\",\"password\":\"password123\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    long id = jdbc.queryForObject("SELECT id FROM public.users WHERE username = ?", Long.class, name);
    return new Account("Bearer " + JSON.readTree(json).get("token").asString(), "u" + id);
  }

  private void trades(Account a, String csv) throws Exception {
    mvc.perform(post("/api/brokers/transactions/upload").header("Authorization", a.auth())
            .contentType("text/csv;charset=UTF-8").content(csv.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isCreated());
  }

  private void account(Account a, String csv) throws Exception {
    mvc.perform(multipart("/api/banks/transactions/{bank}/upload", "Degiro")
            .file(new MockMultipartFile("multipartFile", "Account.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
            .header("Authorization", a.auth()))
        .andExpect(status().isCreated());
  }

  private int count(Account a, String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + a.schema() + "." + table, Integer.class);
  }

  @Test
  void theSameExecutionsTwiceAndInEnglishAreStoredOnceWithTheirCurrencyAndOrder() throws Exception {
    Account a = register();
    trades(a, DegiroFiles.TRANSACTIONS_IT);
    assertEquals(3, count(a, "broker_transaction"), "two fills of the same order in the same minute are two rows");
    trades(a, DegiroFiles.TRANSACTIONS_IT);
    trades(a, DegiroFiles.TRANSACTIONS_EN);
    assertEquals(3, count(a, "broker_transaction"));
    assertEquals(List.of("EUR", "USD", "USD"), jdbc.queryForList("SELECT currency FROM " + a.schema()
        + ".broker_transaction ORDER BY datetime, id", String.class));
    assertEquals(List.of("EUR"), jdbc.queryForList("SELECT DISTINCT fee_currency FROM " + a.schema()
        + ".broker_transaction", String.class));
    assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM " + a.schema() + ".broker_transaction WHERE order_id = ?",
        Integer.class, DegiroFiles.ORDER_2));
  }

  @Test
  void rowsImportedBeforeTheOrderIdGetItInsteadOfADuplicate() throws Exception {
    Account a = register();
    // as the old import left them: no currency, no order id, the two equal fills as one row (the old key)
    jdbc.update("INSERT INTO " + a.schema() + ".broker_transaction (datetime, description, isin, quantity, stock_price, fee) "
        + "VALUES ('2026-11-03 10:15', 'ETF FINTO MONDO', 'IE0000000011', 5, 80.12, 2), "
        + "('2026-11-04 15:30', 'AZIONE FINTA USA', 'US0000000022', 2, 150.50, 0.5)");
    trades(a, DegiroFiles.TRANSACTIONS_IT);
    assertEquals(3, count(a, "broker_transaction"), "the old rows reused, only the fill the old key had merged is added");
    assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + a.schema()
        + ".broker_transaction WHERE order_id IS NULL OR currency IS NULL", Integer.class));
    trades(a, DegiroFiles.TRANSACTIONS_EN);
    assertEquals(3, count(a, "broker_transaction"));
  }

  @Test
  void theExecutionsAreListedAndOneCanBeTakenOut() throws Exception {
    Account a = register();
    trades(a, DegiroFiles.TRANSACTIONS_IT);
    String json = mvc.perform(get("/api/brokers/transactions").header("Authorization", a.auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    var rows = JSON.readTree(json);
    assertEquals(3, rows.size());
    assertEquals("IE0000000011", rows.get(0).get("isin").asString());
    assertEquals(DegiroFiles.ORDER_2, rows.get(1).get("orderId").asString());
    mvc.perform(get("/api/brokers/transactions").param("isin", "IE0000000011").header("Authorization", a.auth()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    long id = rows.get(2).get("id").asLong();
    mvc.perform(delete("/api/brokers/transactions/{id}", id).header("Authorization", a.auth()))
        .andExpect(status().isNoContent());
    assertEquals(2, count(a, "broker_transaction"));
    mvc.perform(delete("/api/brokers/transactions/{id}", id).header("Authorization", a.auth()))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRANSACTION_NOT_FOUND"));
    // another user cannot see them
    Account b = register();
    mvc.perform(get("/api/brokers/transactions").header("Authorization", b.auth()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
  }

  /** one execution in a Transactions.csv in English, the price with four decimals */
  private static String exact(String time, String price, String order) {
    return "Date,Time,Product,ISIN,Reference exchange,Venue,Quantity,Price,,Local value,,Value,,Exchange rate,"
        + "Transaction and/or third party fees,,Total,,Order ID\n"
        + "03-11-2026," + time + ",ETF FINTO MONDO,IE0000000011,EAM,XAMS,5," + price + ",EUR,-400.62,EUR,-400.62,EUR,,"
        + "-2.00,EUR,-402.62,EUR," + order + "\n";
  }

  private tools.jackson.databind.JsonNode check(Account a, String csv) throws Exception {
    return JSON.readTree(mvc.perform(post("/api/brokers/transactions/check").header("Authorization", a.auth())
            .contentType("text/csv;charset=UTF-8").content(csv.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  @Test
  void aRowOfTheOldImportWithTheRoundedPriceIsFoundNotDoubled() throws Exception {
    Account a = register();
    // the old import: the price rounded to the cent, no currency, no order id
    jdbc.update("INSERT INTO " + a.schema() + ".broker_transaction (datetime, description, isin, quantity, stock_price, fee) "
        + "VALUES ('2026-11-03 10:15', 'ETF FINTO MONDO', 'IE0000000011', 5, 80.12, 2)");
    String csv = exact("10:15", "80.1249", DegiroFiles.ORDER_1);
    var checked = check(a, csv);
    assertEquals(1, checked.get("rows").asInt());
    assertEquals(1, checked.get("matched").asInt());
    assertEquals(0, checked.get("fresh").asInt());
    assertEquals(0, count(a, "broker_transaction") - 1, "the check writes nothing");
    assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + a.schema()
        + ".broker_transaction WHERE currency IS NOT NULL", Integer.class), "the check changes nothing");
    trades(a, csv);
    assertEquals(1, count(a, "broker_transaction"));
    assertEquals("80.1249", jdbc.queryForObject("SELECT stock_price::text FROM " + a.schema() + ".broker_transaction",
        String.class).replaceAll("0+$", ""), "the exact price");
    assertEquals("EUR", jdbc.queryForObject("SELECT currency FROM " + a.schema() + ".broker_transaction", String.class));
  }

  @Test
  void theCheckFlagsLookalikesAndTheReviewFindsTheCopiesOfAnOldImport() throws Exception {
    Account a = register();
    // what two imports left: the old copy (rounded, no currency, no order) and the new one (exact, EUR, order)
    jdbc.update("INSERT INTO " + a.schema() + ".broker_transaction (datetime, description, isin, quantity, stock_price, fee) "
        + "VALUES ('2026-11-03 10:15', 'ETF FINTO MONDO', 'IE0000000011', 5, 80.12, 2)");
    jdbc.update("INSERT INTO " + a.schema() + ".broker_transaction (datetime, description, isin, quantity, stock_price, fee, "
        + "currency, fee_currency, order_id) VALUES ('2026-11-03 10:15', 'ETF FINTO MONDO', 'IE0000000011', 5, 80.1249, 2, "
        + "'EUR', 'EUR', ?)", DegiroFiles.ORDER_1);
    long oldId = jdbc.queryForObject("SELECT id FROM " + a.schema() + ".broker_transaction WHERE currency IS NULL", Long.class);
    long newId = jdbc.queryForObject("SELECT id FROM " + a.schema() + ".broker_transaction WHERE currency = 'EUR'", Long.class);
    var review = JSON.readTree(mvc.perform(get("/api/brokers/transactions/review").header("Authorization", a.auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(1, review.get("copies").size());
    assertEquals(oldId, review.get("copies").get(0).get("drop").get("id").asLong());
    assertEquals(newId, review.get("copies").get(0).get("keep").get("id").asLong());
    assertEquals(0, review.get("sales").size());

    // the same execution with another time and another order id: new for the import, but it looks like one there
    var checked = check(a, exact("14:00", "80.13", "0a1b2c3d-0000-4000-8000-000000000009"));
    assertEquals(1, checked.get("fresh").asInt());
    assertEquals(1, checked.get("lookalikes").size());
    assertEquals("2026-11-03", checked.get("fileFrom").asString());
    assertEquals("2026-11-03", checked.get("thereTo").asString());
    assertEquals(2, count(a, "broker_transaction"));
  }

  @Test
  void theUnitsOfTheBrokerAgainstTheOnesInMoney() throws Exception {
    Account a = register();
    trades(a, DegiroFiles.TRANSACTIONS_IT);
    String portfolio = "Product,Symbol/ISIN,Amount,Closing,Local value,,Value in EUR\n"
        + "ETF FINTO MONDO,IE0000000011,4,80.00,EUR 320.00,,320.00\n"
        + "CASH & CASH FUND & FTX CASH (EUR),,,,EUR 10.00,,10.00\n";
    var r = JSON.readTree(mvc.perform(post("/api/brokers/transactions/reconcile").header("Authorization", a.auth())
            .contentType("text/csv;charset=UTF-8").content(portfolio.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(2, r.get("mismatches").asInt());
    assertEquals("IE0000000011", r.get("rows").get(0).get("isin").asString());
    assertEquals(0, r.get("rows").get(0).get("broker").decimalValue().compareTo(new java.math.BigDecimal("4")));
    assertEquals(0, r.get("rows").get(0).get("money").decimalValue().compareTo(new java.math.BigDecimal("5")));
    assertEquals(0, r.get("rows").get(0).get("difference").decimalValue().compareTo(java.math.BigDecimal.ONE));
    assertTrue(r.get("rows").get(1).get("broker").isNull(), "not in the broker's list");

    mvc.perform(post("/api/brokers/transactions/reconcile").header("Authorization", a.auth())
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .content("[{\"isin\":\"IE0000000011\",\"units\":5},{\"isin\":\"us0000000022\",\"units\":4}]"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.mismatches").value(0));
    mvc.perform(post("/api/brokers/transactions/reconcile").header("Authorization", a.auth())
            .contentType("text/csv").content("a,b\n1,2\n"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSV_UNREADABLE"));
  }

  @Test
  void theAccountStatementKeepsUsdDividendsInUsdAndIsNotDoubled() throws Exception {
    Account a = register();
    // a dividend imported before as EUR (the old import wrote EUR on every row)
    jdbc.update("INSERT INTO " + a.schema() + ".bank_transaction (account, datetime, description, amount, fee, currency) "
        + "VALUES ('Degiro', '2026-11-04 07:40', 'Dividendo', 0.48, 0, 'EUR')");
    account(a, DegiroFiles.ACCOUNT_IT);
    account(a, DegiroFiles.ACCOUNT_IT);
    assertEquals(4, count(a, "bank_transaction"));
    assertEquals("USD", jdbc.queryForObject("SELECT currency FROM " + a.schema()
        + ".bank_transaction WHERE description = 'Dividendo'", String.class), "corrected, not converted");
    assertEquals("-0.0700", jdbc.queryForObject("SELECT amount::text FROM " + a.schema()
        + ".bank_transaction WHERE description = 'Ritenuta sul dividendo' AND currency = 'USD'", String.class));
    assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + a.schema()
        + ".bank_transaction WHERE description LIKE '%Sweep%' OR description = 'Cambio valuta'", Integer.class));

    account(a, DegiroFiles.ACCOUNT_EN);
    assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM " + a.schema()
        + ".bank_transaction WHERE currency = 'USD' AND description LIKE 'Dividend%' AND description NOT LIKE 'Dividendo'",
        Integer.class));
  }

  @Test
  void theMigrationKeepsEveryExecutionAndGivesEachAnId() {
    String schema = "migb" + UUID.randomUUID().toString().substring(0, 8);
    org.flywaydb.core.Flyway.configure().dataSource(jdbc.getDataSource()).schemas(schema)
        .locations("classpath:db/tenant").target("4").load().migrate();
    jdbc.update("INSERT INTO " + schema + ".broker_transaction (datetime, description, isin, quantity, stock_price, fee) "
        + "VALUES ('2025-01-01 10:00', 'x', 'IE0000000011', 1, 10, 1), ('2025-01-01 10:00', 'x', 'IE0000000011', 2, 10, 1)");
    assertThrows(Exception.class, () -> jdbc.update("INSERT INTO " + schema
        + ".broker_transaction (datetime, isin, quantity, stock_price) VALUES ('2025-01-01 10:00', 'IE0000000011', 1, 10)"));
    org.flywaydb.core.Flyway.configure().dataSource(jdbc.getDataSource()).schemas(schema)
        .locations("classpath:db/tenant").load().migrate();
    assertEquals(2, jdbc.queryForObject("SELECT count(DISTINCT id) FROM " + schema + ".broker_transaction", Integer.class));
    assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + schema
        + ".broker_transaction WHERE currency IS NOT NULL OR order_id IS NOT NULL", Integer.class));
    jdbc.update("INSERT INTO " + schema + ".broker_transaction (datetime, isin, quantity, stock_price) "
        + "VALUES ('2025-01-01 10:00', 'IE0000000011', 1, 10)");
    assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM " + schema + ".broker_transaction", Integer.class));
    jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
  }

  @Test
  void aFileThatIsNotDegiroIsRefused() throws Exception {
    Account a = register();
    mvc.perform(post("/api/brokers/transactions/upload").header("Authorization", a.auth()).contentType("text/csv")
        .content(DegiroFiles.ACCOUNT_IT)).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("CSV_UNREADABLE"));
    mvc.perform(post("/api/brokers/transactions/upload").header("Authorization", a.auth()).contentType("text/csv")
        .content(" ")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CSV_EMPTY"));
    mvc.perform(multipart("/api/banks/transactions/{bank}/upload", "Degiro")
            .file(new MockMultipartFile("multipartFile", "x.csv", "text/csv", "a,b\n1,2\n".getBytes()))
            .header("Authorization", a.auth()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("FILE_UNREADABLE")).andExpect(jsonPath("$.bank").value("Degiro"));
  }
}
