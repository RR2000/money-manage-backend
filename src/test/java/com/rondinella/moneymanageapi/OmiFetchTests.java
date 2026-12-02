package com.rondinella.moneymanageapi;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Reading the OMI quotes of a property from the Agenzia delle Entrate site, against a fake site that answers with the
 * saved pages (src/test/resources/omi): never the real one. Made-up property, a public zone of a big city.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class OmiFetchTests {

  private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  /** 200, or what the fake site answers to the quotes */
  private static final AtomicInteger QUOTES_STATUS = new AtomicInteger(200);
  private static final List<String> REQUESTS = Collections.synchronizedList(new ArrayList<>());
  private static final HttpServer SITE = fake();

  @Autowired
  MockMvc mvc;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
    registry.add("app.omi.enabled", () -> "true");
    registry.add("app.omi.pause-ms", () -> "0");
    registry.add("app.omi.url", () -> "http://127.0.0.1:" + SITE.getAddress().getPort() + "/servizi/Consultazione");
  }

  @AfterAll
  static void stop() {
    SITE.stop(0);
  }

  @BeforeEach
  void reset() {
    QUOTES_STATUS.set(200);
    REQUESTS.clear();
  }

  private static byte[] page(String name) {
    try (InputStream in = OmiFetchTests.class.getResourceAsStream("/omi/" + name)) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static HttpServer fake() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/servizi/Consultazione/ricerca.htm", ex -> {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        REQUESTS.add(body.contains("level=1") ? "semesters" : "zones");
        byte[] out = page(body.contains("level=1") ? "semesters.htm" : "zones.htm");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
      });
      server.createContext("/servizi/Consultazione/risultato.php", ex -> {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        REQUESTS.add("quotes " + (body.contains("codzona=C3") && body.contains("utilizzo=Residenziale") ? "ok" : "?"));
        if (QUOTES_STATUS.get() != 200) {
          ex.sendResponseHeaders(QUOTES_STATUS.get(), -1);
          ex.close();
          return;
        }
        byte[] out = page("result.htm");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
      });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private String register() throws Exception {
    String body = "{\"username\":\"o" + UUID.randomUUID().toString().substring(0, 8)
        + "\",\"password\":\"password123\",\"sampleData\":false}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    Matcher m = TOKEN.matcher(json);
    assertTrue(m.find());
    return "Bearer " + m.group(1);
  }

  private JsonNode send(MockHttpServletRequestBuilder request, String auth, String body, int status) throws Exception {
    String json = mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
    return json.isEmpty() ? null : JSON.readTree(json);
  }

  private void refused(MockHttpServletRequestBuilder request, String auth, String body, String code) throws Exception {
    mvc.perform(request.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest()).andExpect(status().reason(code));
  }

  private JsonNode details(String auth, long id) throws Exception {
    return JSON.readTree(mvc.perform(get("/api/realestate/{id}/details", id).header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  private static void same(String expected, JsonNode actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), expected + " != " + actual);
  }

  /** a made-up flat bought in March 2025, in a municipality and zone of the saved pages */
  private long flat(String auth) throws Exception {
    return send(post("/api/realestate"), auth, "{\"name\":\"Flat (example)\",\"purchaseDate\":\"2025-03-01\","
        + "\"purchasePrice\":200000,\"currency\":\"EUR\",\"municipalityCode\":\"A944\",\"cadastralSurfaceM2\":80}", 201)
        .get("id").asLong();
  }

  private void settings(String auth, long id, String zone, String type, boolean auto) throws Exception {
    send(put("/api/realestate/{id}/omi-settings", id), auth, "{\"province\":\"bo\",\"zone\":\"" + zone
        + "\",\"band\":\"Semicentrale/EXAMPLE\",\"type\":\"" + type + "\",\"condition\":\"normale\",\"auto\":" + auto + "}",
        200);
  }

  @Test
  void theSemestersFromThePurchaseAreReadOnceAndTheUsersOwnQuoteIsKept() throws Exception {
    String auth = register();
    long id = flat(auth);
    // the user's own quote of 2025 half 2: never overwritten
    send(put("/api/realestate/{id}/omi/{y}/{h}", id, 2025, 2), auth, "{\"minPerM2\":1000,\"maxPerM2\":1200}", 200);
    settings(auth, id, "c3", "abitazioni di tipo economico", true);

    JsonNode result = send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200);
    assertEquals("OK", result.get("status").asString());
    assertEquals(2, result.get("added").asInt(), "2025 half 1 and 2026 half 1");
    assertEquals(1, result.get("alreadyThere").asInt());
    // one request for the semesters, then two for each semester read
    assertEquals(List.of("semesters", "zones", "quotes ok", "zones", "quotes ok"), REQUESTS);

    JsonNode d = details(auth, id);
    JsonNode quotes = d.get("quotes");
    assertEquals(3, quotes.size());
    assertEquals("OMI_AUTO", quotes.get(0).get("source").asString());
    same("2400", quotes.get(0).get("minPerM2"));
    same("2700", quotes.get(0).get("maxPerM2"));
    assertEquals("C3", quotes.get(0).get("zone").asString());
    assertEquals("MANUAL", quotes.get(1).get("source").asString());
    same("1000", quotes.get(1).get("minPerM2"));
    assertEquals("OMI_AUTO", quotes.get(2).get("source").asString());
    assertEquals("OK", d.get("realEstate").get("omiStatus").asString());
    assertFalse(d.get("realEstate").get("omiCheckedAt").isNull());
    assertEquals("Abitazioni di tipo economico", d.get("realEstate").get("omiType").asString());
    assertEquals("NORMALE", d.get("realEstate").get("omiCondition").asString());
    // the estimate uses the quote read: 80 m2 x 2550
    assertEquals("ESTIMATE", d.get("kind").asString());
    same("204000", d.get("value"));

    REQUESTS.clear();
    JsonNode again = send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200);
    assertEquals(0, again.get("added").asInt());
    assertEquals(List.of("semesters"), REQUESTS, "nothing missing: only the list of semesters is asked");

    // typing a quote over one read from the site makes it the user's
    send(put("/api/realestate/{id}/omi/{y}/{h}", id, 2026, 1), auth, "{\"minPerM2\":2000,\"maxPerM2\":2200}", 200);
    assertEquals("MANUAL", details(auth, id).get("quotes").get(2).get("source").asString());
  }

  @Test
  void aZoneOrARowNotOnTheSiteOrTheSiteDownStopsWithACode() throws Exception {
    String auth = register();
    long id = flat(auth);
    settings(auth, id, "Z9", "Abitazioni civili", true);
    assertEquals("NO_ZONE", send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200).get("status").asString());

    settings(auth, id, "C3", "Ville e Villini", true);
    assertEquals("NO_ROW", send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200).get("status").asString());

    settings(auth, id, "C3", "Abitazioni civili", true);
    QUOTES_STATUS.set(503);
    JsonNode down = send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200);
    assertEquals("HTTP_503", down.get("status").asString());
    assertEquals(0, down.get("added").asInt());
    assertEquals(0, details(auth, id).get("quotes").size(), "nothing saved");
    assertEquals("HTTP_503", details(auth, id).get("realEstate").get("omiStatus").asString());
  }

  @Test
  void theSettingsAreCheckedAndTheZonesCanBeListed() throws Exception {
    String auth = register();
    long id = flat(auth);
    refused(put("/api/realestate/{id}/omi-settings", id), auth, "{\"province\":\"BO\",\"auto\":true}", "OMI_NOT_SET");
    refused(put("/api/realestate/{id}/omi-settings", id), auth, "{\"province\":\"BOL\"}", "OMI_PROVINCE");
    refused(put("/api/realestate/{id}/omi-settings", id), auth, "{\"zone\":\"C-3\"}", "OMI_ZONE");
    refused(put("/api/realestate/{id}/omi-settings", id), auth, "{\"type\":\"Castles\"}", "OMI_TYPE");
    refused(put("/api/realestate/{id}/omi-settings", id), auth, "{\"condition\":\"SHINY\"}", "OMI_CONDITION");
    // the switch drives the monthly reading; asking reads now anyway
    settings(auth, id, "C3", "Abitazioni civili", false);
    assertEquals("OK", send(post("/api/realestate/{id}/omi/fetch", id), auth, "", 200).get("status").asString());

    JsonNode zones = JSON.readTree(mvc.perform(get("/api/realestate/omi/zones").param("province", "BO")
            .param("municipality", "A944").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertTrue(zones.size() > 5);
    assertTrue(zones.toString().contains("\"code\":\"C3\""));
    mvc.perform(get("/api/realestate/omi/zones").param("province", "B0").param("municipality", "A944")
        .header("Authorization", auth)).andExpect(status().isBadRequest());
    JsonNode options = JSON.readTree(mvc.perform(get("/api/realestate/omi/options").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertTrue(options.get("types").toString().contains("Abitazioni di tipo economico"));
    assertEquals(3, options.get("conditions").size());
  }
}
