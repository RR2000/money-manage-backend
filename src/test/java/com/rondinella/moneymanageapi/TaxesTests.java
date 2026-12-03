package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.crypto.CryptoModelTests;
import com.rondinella.moneymanageapi.stocks.AlphaVantage;
import com.rondinella.moneymanageapi.stocks.YahooPrices;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Taxes on realised gains through the API: the liability of the 2026 sales at the broker and at a crypto exchange, in
 * the net worth and on the assets page, the latent taxes, paid by hand and back, the regime. Made-up trades.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class TaxesTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;
  /** no market in the tests: the prices come from a CSV */
  @MockitoBean
  AlphaVantage alphaVantage;
  @MockitoBean
  YahooPrices yahoo;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  @BeforeEach
  void noMarket() throws IOException {
    when(alphaVantage.enabled()).thenReturn(false);
    when(yahoo.weekly(anyString())).thenThrow(new IOException("no market in the tests"));
  }

  private String register() throws Exception {
    String body = "{\"username\":\"tx" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode get(String auth, String path) throws Exception {
    return JSON.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private JsonNode put(String auth, String path, String body, int expected) throws Exception {
    String json = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path)
            .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    return json.isEmpty() ? null : JSON.readTree(json);
  }

  private static void same(String expected, JsonNode actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), expected + " != " + actual);
  }

  /**
   * ETF A: 10 at 100 in January 2025, 2 sold at 150 in June 2025 (before the scope), 4 sold at 130 in February 2026
   * (+120); ETF B: 10 at 50 and all sold at 45 in 2026 (-50). Last price of A: 140 (4 left, cost 400: +160).
   */
  private void trades(String auth) throws Exception {
    String a = "IE" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    String b = "IE" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    String csv = "Data,Ora,Prodotto,ISIN,Quantità,Quotazione,,Commissioni di\n"
        + "10-01-2025,10:00,ETF A," + a + ",10,100,EUR,0\n"
        + "16-06-2025,10:00,ETF A," + a + ",-2,150,EUR,0\n"
        + "10-02-2026,10:00,ETF A," + a + ",-4,130,EUR,0\n"
        + "12-01-2026,10:00,ETF B," + b + ",10,50,EUR,0\n"
        + "20-03-2026,10:00,ETF B," + b + ",-10,45,EUR,0\n";
    mvc.perform(post("/api/brokers/transactions/upload").header("Authorization", auth)
            .contentType("text/csv;charset=UTF-8").content(csv.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isCreated());
    mvc.perform(post("/api/instruments/{isin}/prices", a).header("Authorization", auth).contentType("text/csv")
        .content("date,price\n2026-11-02,140\n")).andExpect(status().isOk());
  }

  @Test
  void theLiabilityOfTheSalesInNetWorthAssetsAndClosedByHand() throws Exception {
    String auth = register();
    trades(auth);

    JsonNode taxes = get(auth, "/api/taxes");
    assertEquals(1, taxes.get("liabilities").size(), taxes.toString());
    JsonNode l = taxes.get("liabilities").get(0);
    assertEquals(2026, l.get("year").asInt());
    assertEquals("SECURITIES", l.get("category").asString());
    assertEquals(2, l.get("sales").asInt());
    same("120", l.get("gains"));
    same("-50", l.get("losses"));
    same("70", l.get("net"));
    same("0.26", l.get("rate"));
    same("18.20", l.get("amount"));
    assertEquals("2027-06-30", l.get("dueDate").asString());
    assertNotEquals("PAID", l.get("state").asString());
    same("18.20", taxes.get("open"));
    JsonNode regime = taxes.get("regimes").get(0);
    assertEquals("DEGIRO", regime.get("source").asString());
    assertEquals("DECLARATIVE", regime.get("regime").asString());
    assertFalse(regime.get("set").asBoolean());
    // latent: 26% of the 160 not realised yet
    same("160", taxes.get("latent").get("securitiesGain"));
    same("41.60", taxes.get("latent").get("securitiesTax"));
    same("41.60", taxes.get("latent").get("total"));

    // a debt in the net worth and on the assets page; the latent taxes only beside the total
    JsonNode worth = get(auth, "/api/net-worth");
    same("-18.20", worth.get("today").get("debts"));
    assertEquals(1, worth.get("taxes").get("open").size());
    same("18.20", worth.get("taxes").get("owed"));
    same("41.60", worth.get("taxes").get("latent").get("total"));
    same(worth.get("today").get("total").decimalValue().subtract(new BigDecimal("41.60")).toPlainString(),
        worth.get("taxes").get("netOfLatent"));
    JsonNode assets = get(auth, "/api/assets");
    assertEquals(1, assets.get("taxes").size());
    same("-18.20", assets.get("totals").get(0).get("debts"));
    // in FIRE as a debt: the investable money is less by it
    JsonNode fire = get(auth, "/api/fire");
    same("-18.20", fire.get("facts").get("debts"));

    // paid by hand, then back to automatic
    JsonNode paid = put(auth, "/api/taxes/liabilities/2026/SECURITIES", "{\"paid\":true,\"paidOn\":\"2026-11-30\"}", 200);
    JsonNode closed = paid.get("liabilities").get(0);
    assertEquals("PAID", closed.get("state").asString());
    assertTrue(closed.get("manual").asBoolean());
    assertEquals("2026-11-30", closed.get("paidOn").asString());
    same("0", paid.get("open"));
    same("0", get(auth, "/api/net-worth").get("today").get("debts"));
    JsonNode reset = JSON.readTree(mvc.perform(delete("/api/taxes/liabilities/2026/securities")
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertFalse(reset.get("liabilities").get(0).get("manual").asBoolean());
    same("18.20", reset.get("open"));

    // the broker withholds: nothing is owed
    JsonNode set = put(auth, "/api/taxes/regimes/degiro", "{\"regime\":\"ADMINISTERED\"}", 200);
    assertEquals("ADMINISTERED", set.get("regime").asString());
    assertTrue(set.get("set").asBoolean());
    assertEquals(0, get(auth, "/api/taxes").get("liabilities").size());
    same("0", get(auth, "/api/net-worth").get("today").get("debts"));
  }

  @Test
  void aCryptoGainAt33PercentAndTheWrongRequests() throws Exception {
    String auth = register();
    // the AAA lot sold for 200 (cost 1.30): +198.70; BBB -0.21: net 198.49 at 33%
    String statement = CryptoModelTests.STATEMENT.replace(
        "25.08.26,15.11.22,AAA,3 years,2.5,+ €0.08,- €0.52,+ €0.20,- €1.30,-€1.10",
        "25.08.26,15.11.22,AAA,3 years,2.5,+ €80.00,- €0.52,+ €200.00,- €1.30,+€198.70");
    assertNotEquals(CryptoModelTests.STATEMENT, statement);
    mvc.perform(multipart("/api/crypto/import")
            .file(new MockMultipartFile("file", "statement.csv", "text/csv", statement.getBytes(StandardCharsets.UTF_8)))
            .param("dryRun", "false").header("Authorization", auth))
        .andExpect(status().isOk());
    JsonNode taxes = get(auth, "/api/taxes");
    assertEquals(1, taxes.get("liabilities").size(), taxes.toString());
    JsonNode l = taxes.get("liabilities").get(0);
    assertEquals("CRYPTO", l.get("category").asString());
    same("198.49", l.get("net"));
    same("0.33", l.get("rate"));
    same("65.50", l.get("amount"));
    assertEquals("REVOLUT", taxes.get("regimes").get(0).get("source").asString());
    assertEquals("CRYPTO", taxes.get("regimes").get(0).get("category").asString());
    same("0.33", taxes.get("latent").get("cryptoRate"));

    put(auth, "/api/taxes/regimes/REVOLUT", "{\"regime\":\"NOPE\"}", 400);
    put(auth, "/api/taxes/regimes/NOWHERE", "{\"regime\":\"ADMINISTERED\"}", 400);
    put(auth, "/api/taxes/liabilities/2025/CRYPTO", "{\"paid\":true,\"paidOn\":\"2026-06-30\"}", 400);
    put(auth, "/api/taxes/liabilities/2026/STOCKS", "{\"paid\":true,\"paidOn\":\"2026-06-30\"}", 400);
    put(auth, "/api/taxes/liabilities/2026/CRYPTO", "{\"paid\":true}", 400);
    put(auth, "/api/taxes/liabilities/2026/CRYPTO", "{\"paid\":true,\"paidOn\":\"2025-12-31\"}", 400);
    put(auth, "/api/taxes/liabilities/2026/CRYPTO", "{\"paid\":true,\"paidOn\":\"2099-01-01\"}", 400);
    // kept open by hand: still owed
    JsonNode open = put(auth, "/api/taxes/liabilities/2026/CRYPTO", "{\"paid\":false}", 200);
    assertTrue(open.get("liabilities").get(0).get("manual").asBoolean());
    same("65.50", open.get("open"));
  }

  private static JsonNode operation(JsonNode taxes, String op) {
    for (JsonNode o : taxes.get("cryptoOperations")) {
      if (o.get("operation").asString().equals(op)) {
        return o;
      }
    }
    throw new AssertionError(op + " not in " + taxes.get("cryptoOperations"));
  }

  @Test
  void theCryptoRuleDecidesWhichExchangesAreTaxable() throws Exception {
    String auth = register();
    // the made-up Binance history of CryptoFiscalTests, and the USDC sold for 250 EUR as well (no stored prices in the
    // tests: each coin is priced by its trade for euro that day)
    String history = com.rondinella.moneymanageapi.crypto.CryptoFiscalTests.HISTORY
        + "\"1\",\"2026-03-01 09:55:00\",\"Spot\",\"Transaction Sold\",\"USDC\",\"-277.7777777\",\"\"\n"
        + "\"1\",\"2026-03-01 09:55:00\",\"Spot\",\"Transaction Revenue\",\"EUR\",\"250\",\"\"\n";
    for (int i = 0; i < 2; i++) {
      // the second time nothing is added
      mvc.perform(multipart("/api/crypto/import")
              .file(new MockMultipartFile("file", "binance.csv", "text/csv", history.getBytes(StandardCharsets.UTF_8)))
              .param("source", "binance").param("dryRun", "false").header("Authorization", auth))
          .andExpect(status().isOk()).andExpect(jsonPath("$.added").value(i == 0 ? 18 : 0));
    }

    // no setting: the Agenzia's reading; crypto to USDT and to USDC taxable (+50 each), BTC to ETH not
    JsonNode rule = get(auth, "/api/taxes/crypto-rule");
    assertTrue(rule.get("cryptoToEmt").asBoolean());
    assertTrue(rule.get("cryptoToOtherStable").asBoolean());
    assertFalse(rule.get("set").asBoolean());
    assertFalse(rule.get("differsOnEmt").asBoolean());
    assertTrue(rule.get("assets").toString().contains("{\"asset\":\"USDC\",\"assetClass\":\"EMT_STABLECOIN\"}"),
        rule.toString());
    assertTrue(rule.get("assets").toString().contains("{\"asset\":\"USDT\",\"assetClass\":\"OTHER_STABLECOIN\"}"));
    JsonNode taxes = get(auth, "/api/taxes");
    JsonNode crypto = taxes.get("liabilities").get(0);
    assertEquals("CRYPTO", crypto.get("category").asString());
    same("200", crypto.get("net"));
    same("66.00", crypto.get("amount"));
    assertTrue(operation(taxes, "CRYPTO_TO_OTHER_STABLE").get("taxable").asBoolean());
    same("50", operation(taxes, "CRYPTO_TO_EMT").get("gains"));
    JsonNode swap = operation(taxes, "CRYPTO_TO_CRYPTO");
    assertFalse(swap.get("taxable").asBoolean());
    assertEquals(2026, swap.get("year").asInt());
    assertEquals(1, swap.get("count").asInt());
    // the stablecoins cost what they were worth: sold for it, nothing
    same("0", operation(taxes, "STABLE_TO_EUR").get("net"));
    assertTrue(taxes.get("cryptoRule").get("agenzia").get("cryptoToEmt").asBoolean());

    // only to euro: the stablecoins keep the BTC's cost and the gain comes when they become euro (same total here)
    JsonNode set = put(auth, "/api/taxes/crypto-rule", "{\"cryptoToEmt\":false,\"cryptoToOtherStable\":false}", 200);
    assertTrue(set.get("set").asBoolean());
    assertTrue(set.get("differsOnEmt").asBoolean());
    taxes = get(auth, "/api/taxes");
    assertFalse(operation(taxes, "CRYPTO_TO_OTHER_STABLE").get("taxable").asBoolean());
    assertFalse(operation(taxes, "CRYPTO_TO_EMT").get("taxable").asBoolean());
    same("100", operation(taxes, "STABLE_TO_EUR").get("net"));
    same("200", taxes.get("liabilities").get(0).get("net"));
    // the 0.005 BTC left: worth 250, cost 200
    same("50", taxes.get("latent").get("cryptoGain"));

    put(auth, "/api/taxes/crypto-rule", "{\"cryptoToEmt\":false}", 400);
    put(auth, "/api/taxes/crypto-rule", "{}", 400);
  }
}
