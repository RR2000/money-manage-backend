package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.inflation.Inflation;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real inflation with fixed index data: a fake Eurostat (JSON-stat) with 2% a year exactly from 2000, the source read
 * and stored, the rates and the plan's default from it; the source down keeps the stored data.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class InflationTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final AtomicInteger STATUS = new AtomicInteger(200);
  private static final HttpServer SOURCE = fake();

  @Autowired
  MockMvc mvc;
  @Autowired
  Inflation inflation;
  @Autowired
  JdbcTemplate jdbc;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
    registry.add("app.inflation.url", () -> "http://127.0.0.1:" + SOURCE.getAddress().getPort() + "/data");
  }

  @AfterAll
  static void stop() {
    SOURCE.stop(0);
  }

  /** the index grows 2% a year exactly, month by month, from January 2000 (100) to October 2026 */
  static String jsonStat() {
    StringBuilder index = new StringBuilder();
    StringBuilder values = new StringBuilder();
    YearMonth m = YearMonth.of(2000, 1);
    int i = 0;
    while (!m.isAfter(YearMonth.of(2026, 10))) {
      double v = 100 * Math.pow(1.02, i / 12.0);
      index.append(i == 0 ? "" : ",").append('"').append(m).append("\":").append(i);
      values.append(i == 0 ? "" : ",").append('"').append(i).append("\":").append(String.format(java.util.Locale.ROOT, "%.4f", v));
      m = m.plusMonths(1);
      i++;
    }
    // a month announced without a value yet
    index.append(",\"2026-11\":").append(i);
    return "{\"version\":\"2.0\",\"updated\":\"2026-11-30T11:00:00+0100\",\"value\":{" + values + "},"
        + "\"dimension\":{\"time\":{\"category\":{\"index\":{" + index + "}}}}}";
  }

  private static HttpServer fake() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/data", ex -> {
        try (ex) {
          byte[] raw = jsonStat().getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(STATUS.get(), STATUS.get() == 200 ? raw.length : -1);
          if (STATUS.get() == 200) {
            ex.getResponseBody().write(raw);
          }
        }
      });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void theSourceIsReadAndTheRatesComeFromIt() throws Exception {
    STATUS.set(200);
    assertEquals(322, inflation.refresh());
    JsonNode info = info();
    assertTrue(info.get("available").asBoolean());
    assertEquals("2000-01", info.get("firstMonth").asString());
    assertEquals("2026-10", info.get("lastMonth").asString());
    assertEquals(0, new BigDecimal("2.00").compareTo(new BigDecimal(info.get("last12Months").asString())));
    assertEquals(0, new BigDecimal("2.00").compareTo(new BigDecimal(info.get("tenYearAverage").asString())));
    assertEquals(0, new BigDecimal("2.0").compareTo(new BigDecimal(info.get("defaultRate").asString())));
    assertTrue(info.get("source").asString().startsWith("Eurostat HICP"));
    // the plans: the real inflation with its default for a new plan
    JsonNode plans = JSON.readTree(mvc.perform(get("/api/plans").header("Authorization", auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(0, new BigDecimal("2.0").compareTo(new BigDecimal(plans.get("inflation").get("defaultRate").asString())));

    // euro of 2016-10 in euro of 2026-10: 10 years at 2%
    assertEquals(Math.pow(1.02, 10), inflation.factor(YearMonth.of(2016, 10), YearMonth.of(2026, 10)), 1e-6);
    JsonNode index = JSON.readTree(mvc.perform(get("/api/inflation/index").param("from", "2026-01")
        .header("Authorization", auth())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(10, index.get("points").size());

    // the source down: the data stay, the error is said
    STATUS.set(503);
    assertEquals(-1, inflation.refresh());
    inflation.forget();
    JsonNode after = info();
    assertTrue(after.get("available").asBoolean());
    assertEquals("HTTP_503", after.get("lastError").asString());
    assertEquals("2026-10", after.get("lastMonth").asString());
    STATUS.set(200);
    inflation.refresh();
  }

  private JsonNode info() throws Exception {
    return JSON.readTree(mvc.perform(get("/api/inflation").header("Authorization", auth())).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString());
  }

  private String auth() throws Exception {
    String body = "{\"username\":\"inf" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }
}
