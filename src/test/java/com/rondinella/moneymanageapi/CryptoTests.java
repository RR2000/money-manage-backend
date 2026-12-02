package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.crypto.CryptoModelTests;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Crypto through the API: a statement merged in (nothing twice), holdings, net worth, FIRE. Made-up rows. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class CryptoTests {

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
    String body = "{\"username\":\"cr" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode upload(String auth, boolean dryRun, String source, int expected) throws Exception {
    var req = multipart("/api/crypto/import")
        .file(new MockMultipartFile("file", "statement.csv", "text/csv",
            CryptoModelTests.STATEMENT.getBytes(StandardCharsets.UTF_8)))
        .param("dryRun", String.valueOf(dryRun)).header("Authorization", auth);
    if (source != null) {
      req.param("source", source);
    }
    return JSON.readTree(mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString());
  }

  private JsonNode get(String auth, String path) throws Exception {
    return JSON.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  @Test
  void aStatementMergedInHoldingsNetWorthAndFire() throws Exception {
    String auth = register();
    JsonNode dry = upload(auth, true, null, 200);
    assertEquals("REVOLUT", dry.get("source").asString());
    assertEquals(8, dry.get("fresh").asInt());
    assertEquals(0, dry.get("added").asInt());
    assertEquals(8, upload(auth, false, "revolut", 200).get("added").asInt());
    JsonNode again = upload(auth, true, null, 200);
    assertEquals(8, again.get("existing").asInt());
    assertEquals(0, again.get("fresh").asInt());
    upload(auth, true, "NOWHERE", 400);

    JsonNode crypto = get(auth, "/api/crypto");
    assertEquals(java.util.List.of("REVOLUT"), JSON.convertValue(crypto.get("sources"), java.util.List.class));
    assertEquals("STB", crypto.get("holdings").get(0).get("asset").asString());
    assertEquals(-1.31, crypto.get("totals").get("realised").asDouble(), 0.001);
    assertTrue(crypto.get("history").size() > 1);

    // in the net worth and investable for FIRE: STB at its last unit price (0.86, no stored price in the tests)
    double value = crypto.get("totals").get("value").asDouble();
    assertTrue(value > 850, "value " + value);
    assertEquals(value, get(auth, "/api/net-worth").get("today").get("crypto").asDouble(), 0.001);
    assertEquals(value, get(auth, "/api/fire").get("facts").get("investable").asDouble(), 0.001);
  }

  @Test
  void aBinanceHistoryMergedInNextToRevolut() throws Exception {
    String auth = register();
    var req = multipart("/api/crypto/import")
        .file(new MockMultipartFile("file", "binance.csv", "text/csv",
            com.rondinella.moneymanageapi.crypto.BinanceImporterTests.LEDGER.getBytes(StandardCharsets.UTF_8)))
        .param("source", "binance").header("Authorization", auth);
    JsonNode dry = JSON.readTree(mvc.perform(req.param("dryRun", "true")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString());
    assertEquals("BINANCE", dry.get("source").asString());
    int fresh = dry.get("fresh").asInt();
    assertTrue(fresh > 10, dry.toString());
    var write = multipart("/api/crypto/import")
        .file(new MockMultipartFile("file", "binance.csv", "text/csv",
            com.rondinella.moneymanageapi.crypto.BinanceImporterTests.LEDGER.getBytes(StandardCharsets.UTF_8)))
        .param("source", "binance").param("dryRun", "false").header("Authorization", auth);
    JsonNode written = JSON.readTree(mvc.perform(write).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(fresh, written.get("added").asInt());
    upload(auth, false, "revolut", 200);
    JsonNode crypto = get(auth, "/api/crypto");
    assertEquals(java.util.List.of("BINANCE", "REVOLUT"), JSON.convertValue(crypto.get("sources"), java.util.List.class));
    // the half AAA still at Binance, at the price of its last trade (80 EUR for 0.5)
    boolean aaa = false;
    for (JsonNode h : crypto.get("holdings")) {
      if (h.get("asset").asString().equals("AAA")) {
        aaa = true;
        assertEquals("BINANCE", h.get("source").asString());
        assertEquals(50.0, h.get("cost").asDouble(), 0.001);
      }
    }
    assertTrue(aaa, crypto.toString());
  }
}
