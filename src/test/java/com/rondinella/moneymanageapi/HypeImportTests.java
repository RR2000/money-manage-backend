package com.rondinella.moneymanageapi;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** A made-up Hype statement (PDF) through the API: checked, merged into a new account, nothing doubled the second time. */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class HypeImportTests {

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
    String body = "{\"username\":\"hy" + UUID.randomUUID().toString().substring(0, 8) + "\",\"password\":\"password123\"}";
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return "Bearer " + JSON.readTree(json).get("token").asString();
  }

  private JsonNode send(String auth, byte[] pdf, String param, String value, boolean dryRun) throws Exception {
    return JSON.readTree(mvc.perform(multipart("/api/imports/hype/statements")
            .file(new MockMultipartFile("files", "hype-2020.pdf", "application/pdf", pdf))
            .param(param, value).param("dryRun", String.valueOf(dryRun)).header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  @Test
  void checkedThenMergedIntoANewAccountThenFoundAgain() throws Exception {
    String auth = register();
    byte[] pdf = com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests.pdf(
        List.of(com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests.PAGE_1,
            com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests.PAGE_2));
    JsonNode dry = send(auth, pdf, "newAccount", "Hype prova", true);
    assertTrue(dry.get("dryRun").asBoolean());
    assertEquals(1, dry.get("filesOk").asInt());
    assertEquals(3, dry.get("files").get(0).get("movements").asInt());
    assertEquals(3, dry.get("account").get("fresh").asInt());
    assertEquals(0, dry.get("account").get("added").asInt());

    JsonNode written = send(auth, pdf, "newAccount", "Hype prova", false);
    assertEquals(3, written.get("account").get("added").asInt());
    assertEquals(0, written.get("account").get("balanceMismatches").asInt(), "the balance of every day is the statement's");

    JsonNode again = send(auth, pdf, "account", "Hype prova", false);
    assertEquals(3, again.get("account").get("matched").asInt());
    assertEquals(0, again.get("account").get("added").asInt());
    assertEquals(0, again.get("account").get("ambiguous").asInt());

    // not a Hype statement: said, nothing merged
    JsonNode bad = JSON.readTree(mvc.perform(multipart("/api/imports/hype/statements")
            .file(new MockMultipartFile("files", "x.pdf", "application/pdf", "not a pdf".getBytes()))
            .param("account", "Hype prova").param("dryRun", "true").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals("UNREADABLE", bad.get("files").get(0).get("error").asString());
    assertTrue(bad.get("account").isNull());
  }
}
