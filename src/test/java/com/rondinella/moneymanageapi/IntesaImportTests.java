package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.Sec;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.Style;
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
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.mov;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Intesa statements (made-up PDFs) merged through the API: every quarter checked, the ones that reconcile merged into
 * the account and the Salvadanaio into its own, dry run first, nothing twice.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
@Import(ManualMovements.class)
class IntesaImportTests {

  private static final JsonMapper JSON = JsonMapper.builder().build();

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
    String body = "{\"username\":\"in" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private static Map<String, byte[]> statements() throws Exception {
    byte[] q3 = IntesaPdfs.statement(Style.TEXT, LocalDate.of(2025, 6, 30),
        Sec.of("1000.00", mov("2025-07-01", "234.56", "Accredito esempio", "MITT.: ESEMPIO SPA")), Sec.of("100.00"));
    byte[] q4 = IntesaPdfs.statement(Style.IMAGES, LocalDate.of(2025, 9, 30),
        Sec.of("1234.56",
            mov("2025-10-02", "-12.50", "Pagamento POS", "PRESSO NEGOZIO ESEMPIO"),
            mov("2025-10-15", "2000.00", "Bonifico a Vostro favore disposto da:", "MITT.: DATORE ESEMPIO SRL"),
            mov("2025-11-03", "-1050.25", "Bonifico da Voi disposto a favore di:", "BENEF.: AFFITTO ESEMPIO")),
        Sec.of("100.00", mov("2025-11-10", "50.00", "Versamento su XME Salvadanaio")));
    // opens at a balance that is not the closing of the quarter before: not imported
    byte[] q1 = IntesaPdfs.statement(Style.TEXT, LocalDate.of(2025, 12, 31),
        Sec.of("9.99", mov("2026-01-05", "-1.00", "Commissione")), Sec.of("150.00"));
    return Map.of("q3.pdf", q3, "q4.pdf", q4, "q1.pdf", q1);
  }

  private JsonNode send(String auth, Map<String, String> params, boolean dryRun, int expected) throws Exception {
    var req = multipart("/api/imports/intesa/statements");
    for (var e : statements().entrySet()) {
      req.file(new MockMultipartFile("files", e.getKey(), "application/pdf", e.getValue()));
    }
    req.file(new MockMultipartFile("files", "notes.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8)));
    params.forEach(req::param);
    req.param("dryRun", String.valueOf(dryRun)).header("Authorization", auth);
    String out = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    return JSON.readTree(out);
  }

  @Test
  void theQuartersThatReconcileAreMergedNothingTwice() throws Exception {
    String auth = register();
    // the account is there, synced from the bank: one movement of the statements already in it
    movements.add(auth, "[{\"account\":\"Intesa\",\"datetime\":\"2025-10-03T09:00:00\",\"description\":\"POS NEGOZIO ESEMPIO\","
        + "\"amount\":-12.50,\"fee\":0,\"currency\":\"EUR\"}]");
    mvc.perform(post("/api/banks/transactions/accounts/Intesa/balance").header("Authorization", auth)
        .contentType(MediaType.APPLICATION_JSON).content("{\"amountToday\":2171.81}")).andExpect(status().isOk());
    Map<String, String> into = Map.of("accountId", AccountPages.idOf("Intesa"));

    JsonNode dry = send(auth, into, true, 200);
    assertEquals(4, dry.get("quarters").size());
    assertEquals("UNREADABLE", dry.get("quarters").get(0).get("problems").get(0).asString());
    assertEquals("2025Q3", dry.get("quarters").get(1).get("quarter").asString());
    assertEquals("IMAGE_AMOUNTS", dry.get("quarters").get(2).get("kind").asString());
    assertTrue(dry.get("quarters").get(2).get("ok").asBoolean());
    assertFalse(dry.get("quarters").get(3).get("ok").asBoolean());
    assertEquals("CHAIN", dry.get("quarters").get(3).get("problems").get(0).asString());
    assertEquals(2, dry.get("quartersOk").asInt());
    JsonNode account = dry.get("account");
    assertEquals("Intesa", account.get("account").asString());
    assertEquals(1, account.get("matched").asInt());
    assertEquals(3, account.get("fresh").asInt());
    assertEquals(0, account.get("added").asInt());
    assertEquals("Intesa Salvadanaio", dry.get("salvadanaio").get("account").asString());
    assertEquals(1, dry.get("salvadanaio").get("fresh").asInt());

    JsonNode done = send(auth, into, false, 200);
    assertEquals(3, done.get("account").get("added").asInt());
    assertEquals(1, done.get("salvadanaio").get("added").asInt());
    // the new account takes the closing of the last quarter merged as its balance
    JsonNode page = JSON.readTree(mvc.perform(get("/api/money-accounts/" + AccountPages.idOf("Intesa Salvadanaio"))
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(150.00, page.get("balance").asDouble(), 0.001);

    JsonNode again = send(auth, into, true, 200);
    assertEquals(0, again.get("account").get("fresh").asInt());
    assertEquals(4, again.get("account").get("matched").asInt());
    assertEquals(0, again.get("salvadanaio").get("fresh").asInt());

    send(auth, Map.of(), true, 400);
    send(auth, Map.of("accountId", AccountPages.idOf("Intesa"), "salvadanaioAccount", "intesa"), true, 400);
  }
}
