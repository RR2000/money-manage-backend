package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.crypto.BscBalancesTests;
import com.rondinella.moneymanageapi.crypto.JsonRpcTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Watch-only wallets through the API: added, read (recorded answers of a node, never a real one), in the crypto
 * holdings and in the net worth, deleted. Made-up addresses and tokens.
 */
@SpringBootTest(properties = {"app.auth.max-registrations=10000", "app.crypto.wallets.enabled=true",
    "app.crypto.wallets.bsc.rpc-url=http://node.invalid",
    "app.crypto.wallets.bsc.tokens=ZZWT=0x00000000000000000000000000000000000000a1"})
@AutoConfigureMockMvc
class CryptoWalletsTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TOKEN = "0x00000000000000000000000000000000000000a1";

  /** no BNB; 1234.5 ZZWT (18 decimals) */
  @TestConfiguration
  static class RecordedNode {
    @Bean
    @Primary
    JsonRpcTransport recordedNode() {
      return new BscBalancesTests.RecordedNode("0x0", Map.of(TOKEN, "42ec210956b3ba0000"), Map.of(TOKEN, "12"));
    }
  }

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

  private String register() throws Exception {
    String body = "{\"username\":\"wa" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode call(String auth, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
                        int expected) throws Exception {
    String body = mvc.perform(req.header("Authorization", auth)).andExpect(status().is(expected)).andReturn()
        .getResponse().getContentAsString();
    return body.isEmpty() ? null : JSON.readTree(body);
  }

  private JsonNode add(String auth, String body, int expected) throws Exception {
    return call(auth, post("/api/crypto/wallets").contentType(MediaType.APPLICATION_JSON).content(body), expected);
  }

  @Test
  void aWalletAddedReadValuedAndDeleted() throws Exception {
    String auth = register();
    LocalDate today = LocalDate.now(ZoneId.of("Europe/Rome"));
    jdbc.update("INSERT INTO public.crypto_price (symbol, day, eur) VALUES ('ZZWT', ?, 2) ON CONFLICT DO NOTHING",
        Date.valueOf(today.minusDays(1)));

    JsonNode empty = call(auth, get("/api/crypto/wallets"), 200);
    assertTrue(empty.get("enabled").asBoolean());
    assertFalse(empty.get("historyConfigured").asBoolean());
    assertEquals("[\"BNB\",\"ZZWT\"]", empty.get("assets").toString());
    assertEquals(0, empty.get("wallets").size());
    // no indexer here: no history, no tokens; a choice on a token never seen is refused
    assertEquals(0, empty.get("tokens").size());
    assertEquals("TOKEN_NOT_FOUND", call(auth, put("/api/crypto/wallets/tokens/0x" + "0".repeat(39) + "c")
        .contentType(MediaType.APPLICATION_JSON).content("{\"choice\":\"WHITELIST\"}"), 404).get("code").asString());
    assertEquals("WALLET_HISTORY_OFF", call(auth, post("/api/crypto/wallets/history"), 409).get("code").asString());

    assertEquals("WALLET_ADDRESS", add(auth, "{\"chain\":\"BSC\",\"address\":\"0x123\",\"label\":\"Cold\"}", 400)
        .get("code").asString());
    assertEquals("WALLET_CHAIN", add(auth, "{\"chain\":\"BTC\",\"address\":\"" + BscBalancesTests.WALLET + "\"}", 400)
        .get("code").asString());
    assertEquals("WALLET_LABEL", add(auth, "{\"address\":\"" + BscBalancesTests.WALLET
        + "\",\"label\":\"a label far too long\"}", 400).get("code").asString());

    // upper case is taken and kept lower case
    JsonNode added = add(auth, "{\"chain\":\"bsc\",\"address\":\"" + BscBalancesTests.WALLET.toUpperCase()
        .replace("0X", "0x") + "\",\"label\":\" Cold \"}", 201);
    assertEquals(BscBalancesTests.WALLET, added.get("address").asString());
    assertEquals("Cold", added.get("label").asString());
    assertEquals("BSC Cold", added.get("source").asString());
    long id = added.get("id").asLong();
    assertEquals("WALLET_EXISTS", add(auth, "{\"address\":\"" + BscBalancesTests.WALLET + "\",\"label\":\"Other\"}", 409)
        .get("code").asString());
    assertEquals("WALLET_LABEL_TAKEN", add(auth, "{\"address\":\"0x" + "0".repeat(39) + "2\",\"label\":\"cold\"}", 409)
        .get("code").asString());

    JsonNode read = call(auth, post("/api/crypto/wallets/refresh"), 200);
    JsonNode w = read.get("wallets").get(0);
    assertNotNull(w.get("lastRefreshAt").asString());
    assertTrue(w.get("lastError").isNull());
    assertEquals(today.toString(), w.get("firstDay").asString());
    // BNB is zero: only the token
    assertEquals(1, w.get("balances").size(), w.toString());
    assertEquals("ZZWT", w.get("balances").get(0).get("asset").asString());
    assertEquals(1234.5, w.get("balances").get(0).get("units").asDouble(), 1e-9);
    assertEquals(2469.0, w.get("value").asDouble(), 0.001);

    // in the crypto holdings, as its own source, cost = its value at the first reading
    JsonNode crypto = call(auth, get("/api/crypto"), 200);
    assertTrue(crypto.get("sources").toString().contains("BSC Cold"), crypto.get("sources").toString());
    JsonNode h = crypto.get("holdings").get(0);
    assertEquals("BSC Cold", h.get("source").asString());
    assertEquals(2469.0, h.get("value").asDouble(), 0.001);
    assertEquals(2469.0, h.get("cost").asDouble(), 0.001);
    // and in the net worth of today
    assertEquals(2469.0, call(auth, get("/api/net-worth"), 200).get("today").get("crypto").asDouble(), 0.001);

    call(auth, delete("/api/crypto/wallets/" + id), 204);
    call(auth, delete("/api/crypto/wallets/" + id), 404);
    assertEquals(0, call(auth, get("/api/crypto/wallets"), 200).get("wallets").size());
    assertEquals(0, call(auth, get("/api/crypto"), 200).get("holdings").size());
  }
}
