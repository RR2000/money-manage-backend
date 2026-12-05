package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.brokertransactions.DegiroFiles;
import com.rondinella.moneymanageapi.imports.ImportFiles;
import com.rondinella.moneymanageapi.imports.ImportKind;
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
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The upload page's backend: the kinds of file, what made-up files of every kind are (by their content), the account
 * each would go into, that the detection writes nothing, the history of the real imports, and the dry runs of the bank
 * upload. No real data.
 */
@SpringBootTest(properties = "app.auth.max-registrations=10000")
@AutoConfigureMockMvc
class ImportDetectTests {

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
    String name = "im" + UUID.randomUUID().toString().substring(0, 8);
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + name + "\",\"password\":\"password123\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    long id = jdbc.queryForObject("SELECT id FROM public.users WHERE username = ?", Long.class, name);
    return new Account("Bearer " + JSON.readTree(json).get("token").asString(), "u" + id);
  }

  private JsonNode detect(Account a, List<ImportFiles.Sample> files) throws Exception {
    MockMultipartHttpServletRequestBuilder request = multipart("/api/imports/detect");
    for (ImportFiles.Sample f : files) {
      request.file(new MockMultipartFile("files", f.name(), "application/octet-stream", f.bytes()));
    }
    return JSON.readTree(mvc.perform(request.header("Authorization", a.auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("files");
  }

  private JsonNode detectOne(Account a, String name, byte[] bytes) throws Exception {
    return detect(a, List.of(new ImportFiles.Sample(name, bytes, null))).get(0);
  }

  private int count(Account a, String sql) {
    return jdbc.queryForObject(sql.replace("{s}", a.schema()), Integer.class);
  }

  private void movement(Account a, String account) {
    jdbc.update("INSERT INTO " + a.schema() + ".bank_transaction (account, datetime, description, amount, fee, currency) "
        + "VALUES (?, '2026-01-01 10:00', 'Apertura', 10, 0, 'EUR')", account);
  }

  private static List<String> texts(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(n -> out.add(n.asString()));
    return out;
  }

  @Test
  void theKindsInMenuOrder() throws Exception {
    Account a = register();
    JsonNode kinds = JSON.readTree(mvc.perform(get("/api/imports/kinds").header("Authorization", a.auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(ImportKind.values().length, kinds.size());
    assertEquals("REVOLUT", kinds.get(0).get("kind").asString());
    assertEquals("PRICES", kinds.get(kinds.size() - 1).get("kind").asString());
    JsonNode degiro = kinds.get(ImportKind.DEGIRO_TRANSACTIONS.ordinal());
    assertEquals("/api/brokers/transactions/upload", degiro.get("endpoint").asString());
    assertEquals("/api/brokers/transactions/check", degiro.get("checkEndpoint").asString());
    assertTrue(degiro.get("checkFirst").asBoolean());
    assertTrue(degiro.get("fileParam").isNull(), "the CSV is the body");
    JsonNode intesa = kinds.get(ImportKind.INTESA_PDF.ordinal());
    assertTrue(intesa.get("needsAccount").asBoolean());
    assertFalse(intesa.get("fixedAccount").asBoolean());
    assertTrue(intesa.get("multiple").asBoolean());
    assertEquals(".pdf", intesa.get("accept").asString());
    JsonNode unicredit = kinds.get(ImportKind.UNICREDIT.ordinal());
    assertTrue(unicredit.get("fixedAccount").asBoolean());
    assertEquals("multipartFile", unicredit.get("fileParam").asString());
    assertFalse(kinds.get(ImportKind.DEGIRO_PORTFOLIO.ordinal()).get("checkFirst").asBoolean(), "itself a check");
  }

  @Test
  void everyKindIsToldByItsContentAndTheUnknownOnesAreSaidSo() throws Exception {
    Account a = register();
    List<ImportFiles.Sample> samples = ImportFiles.everyKind();
    JsonNode files = detect(a, samples);
    assertEquals(samples.size(), files.size());
    for (int i = 0; i < samples.size(); i++) {
      ImportFiles.Sample s = samples.get(i);
      JsonNode f = files.get(i);
      assertEquals(s.name(), f.get("file").asString());
      if (s.kind() == null) {
        assertTrue(f.get("kind").isNull(), f.toString());
        assertFalse(f.get("sure").asBoolean());
        assertEquals("UNKNOWN", f.get("reason").asString());
        assertTrue(f.get("account").isNull());
        continue;
      }
      assertEquals(s.kind().name(), f.get("kind").asString(), s.name() + ": " + f);
      assertEquals(0, f.get("others").size(), s.name() + ": " + f);
      if (s.kind() == ImportKind.PRICES) {
        assertFalse(f.get("sure").asBoolean(), "the ISIN is always the user's choice");
        assertTrue(f.get("reason").isNull());
      } else if (s.kind().needsAccount() && !s.kind().fixedAccount()) {
        // a new user has no account: one to make is proposed, the file itself is sure
        assertTrue(f.get("sure").asBoolean(), f.toString());
        assertEquals("NO_ACCOUNT", f.get("reason").asString(), f.toString());
        assertTrue(f.get("account").get("name").isNull());
        assertFalse(f.get("account").get("suggestedNew").isNull());
      } else {
        assertTrue(f.get("sure").asBoolean(), f.toString());
        assertTrue(f.get("reason").isNull(), f.toString());
        assertEquals(s.kind().needsAccount(), !f.get("account").isNull(), f.toString());
      }
    }
  }

  @Test
  void aFileWithTwoImportsInItIsAmbiguous() throws Exception {
    Account a = register();
    JsonNode f = detectOne(a, "statement.csv", ImportFiles.REVOLUT_WITH_CRYPTO.getBytes(StandardCharsets.UTF_8));
    assertEquals("REVOLUT", f.get("kind").asString(), "the first in menu order");
    assertEquals(List.of("REVOLUT_CRYPTO"), texts(f.get("others")));
    assertFalse(f.get("sure").asBoolean());
    assertEquals("SEVERAL_KINDS", f.get("reason").asString());

    // the columns of two Degiro exports in one header
    String both = "Date,ISIN,Quantity,Price,Description,Change\n03-11-2026,IE0000000011,5,80.12,Buy,-400.60\n";
    JsonNode d = detectOne(a, "both.csv", both.getBytes(StandardCharsets.UTF_8));
    assertEquals("DEGIRO_TRANSACTIONS", d.get("kind").asString());
    assertEquals(List.of("DEGIRO_CASH"), texts(d.get("others")));
    assertEquals("SEVERAL_KINDS", d.get("reason").asString());

    // an Intesa XLSX that does not name the bank: the layout only, not sure
    JsonNode x = detectOne(a, "movimenti.xlsx", ImportFiles.intesaXlsx(false));
    assertEquals("INTESA_XLSX", x.get("kind").asString());
    assertFalse(x.get("sure").asBoolean());
    assertTrue(x.get("reason").isNull());
  }

  @Test
  void aSavingsStatementGoesIntoItsDerivedSavingsAccount() throws Exception {
    Account a = register();
    movement(a, "Revolut");
    // the savings account is derived from the main account's transfers until its statement replaces the estimate
    jdbc.update("INSERT INTO " + a.schema() + ".derived_account (name, source_account, patterns, currency) "
        + "VALUES ('Deposito Revolut', 'Revolut', 'savings', 'EUR')");
    JsonNode files = detect(a, List.of(
        new ImportFiles.Sample("savings.csv", ImportFiles.REVOLUT_SAVINGS.getBytes(StandardCharsets.UTF_8), null),
        new ImportFiles.Sample("revolut.csv", ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8), null)));

    JsonNode savings = files.get(0);
    assertEquals("REVOLUT_SAVINGS", savings.get("kind").asString());
    assertEquals("Deposito Revolut", savings.get("account").get("name").asString());
    assertEquals(List.of("Deposito Revolut"), texts(savings.get("account").get("candidates")));
    assertTrue(savings.get("account").get("suggestedNew").isNull(), "never a second savings account");
    assertTrue(savings.get("sure").asBoolean());
    // the main account's statement never goes into the derived one
    assertEquals(List.of("Revolut"), texts(files.get(1).get("account").get("candidates")));
  }

  @Test
  void aStatementOfOneSectionGoesSurelyIntoTheAccountNamedAfterIt() throws Exception {
    Account a = register();
    for (String account : List.of("Revolut", "Revolut Bills", "Revolut NOK")) {
      movement(a, account);
    }
    JsonNode bills = detect(a, List.of(new ImportFiles.Sample("statement.csv",
        ImportFiles.REVOLUT_BILLS.getBytes(StandardCharsets.UTF_8), null))).get(0);
    assertEquals("REVOLUT", bills.get("kind").asString());
    assertEquals("Revolut Bills", bills.get("account").get("name").asString());
    assertTrue(bills.get("account").get("named").asBoolean());
    assertTrue(bills.get("sure").asBoolean());
    assertTrue(bills.get("reason").isNull());
    // the others still offered
    assertEquals(List.of("Revolut Bills", "Revolut", "Revolut NOK"), texts(bills.get("account").get("candidates")));

    // the plain export ("Current") with no account named after it: several, the user chooses
    JsonNode current = detect(a, List.of(new ImportFiles.Sample("revolut.csv",
        ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8), null))).get(0);
    assertEquals("Revolut", current.get("account").get("name").asString());
    assertFalse(current.get("account").get("named").asBoolean());
    assertFalse(current.get("sure").asBoolean());
    assertEquals("SEVERAL_ACCOUNTS", current.get("reason").asString());
  }

  @Test
  void theAccountIsGuessedAmongTheUsersAccounts() throws Exception {
    Account a = register();
    for (String account : List.of("Revolut_Current", "Revolut Bills", "Revolut Savings", "Intesa",
        "Intesa Salvadanaio", "Unicredit", "Revolut Vacanze")) {
      movement(a, account);
    }
    // a derived account (its rows made from another account's transfers) never takes a file
    jdbc.update("INSERT INTO " + a.schema() + ".derived_account (name, source_account, patterns, currency) "
        + "VALUES ('Revolut Vacanze', 'Revolut_Current', 'vacanze', 'EUR')");
    JsonNode files = detect(a, List.of(
        new ImportFiles.Sample("revolut.csv", ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8), null),
        new ImportFiles.Sample("savings.csv", ImportFiles.REVOLUT_SAVINGS.getBytes(StandardCharsets.UTF_8), null),
        new ImportFiles.Sample("intesa.pdf", ImportFiles.intesaPdf(
            com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.Style.TEXT), null),
        new ImportFiles.Sample("hype.pdf", com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests.pdf(
            List.of(com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests.PAGE_1)), null),
        new ImportFiles.Sample("unicredit.csv", ImportFiles.UNICREDIT.getBytes(StandardCharsets.UTF_8), null),
        new ImportFiles.Sample("Account.csv", DegiroFiles.ACCOUNT_IT.getBytes(StandardCharsets.UTF_8), null),
        new ImportFiles.Sample("intesa.xlsx", ImportFiles.intesaXlsx(true), null),
        new ImportFiles.Sample("cu.pdf", com.rondinella.moneymanageapi.salary.PayslipFixtures.certificate2025(), null)));

    // several: the one named after the product of the file first; the savings account is not one. The file has one
    // product only ("Current") and one account is named after it: that one, sure
    JsonNode revolut = files.get(0);
    assertEquals(List.of("Revolut_Current", "Revolut Bills"), texts(revolut.get("account").get("candidates")));
    assertEquals("Revolut_Current", revolut.get("account").get("name").asString());
    // the ids of the account pages, the candidates' in the same order
    assertEquals(AccountPages.idOf("Revolut_Current"), revolut.get("account").get("id").asString());
    assertEquals(List.of(AccountPages.idOf("Revolut_Current"), AccountPages.idOf("Revolut Bills")),
        texts(revolut.get("account").get("candidateIds")));
    assertTrue(revolut.get("sure").asBoolean());
    assertTrue(revolut.get("reason").isNull());
    assertTrue(revolut.get("account").get("named").asBoolean());
    assertFalse(revolut.get("account").get("fixed").asBoolean());

    // one
    JsonNode savings = files.get(1);
    assertEquals("Revolut Savings", savings.get("account").get("name").asString());
    assertTrue(savings.get("sure").asBoolean());
    assertTrue(savings.get("reason").isNull());
    JsonNode intesa = files.get(2);
    assertEquals(List.of("Intesa"), texts(intesa.get("account").get("candidates")), "not the Salvadanaio");
    assertTrue(intesa.get("sure").asBoolean());

    // none: a new one proposed
    JsonNode hype = files.get(3);
    assertTrue(hype.get("account").get("name").isNull());
    assertTrue(hype.get("account").get("id").isNull());
    assertEquals(0, hype.get("account").get("candidateIds").size());
    assertEquals("Hype", hype.get("account").get("suggestedNew").asString());
    assertEquals("NO_ACCOUNT", hype.get("reason").asString());

    // fixed by the importer, there or not yet
    JsonNode unicredit = files.get(4);
    assertTrue(unicredit.get("account").get("fixed").asBoolean());
    assertEquals("Unicredit", unicredit.get("account").get("name").asString());
    assertEquals(List.of("Unicredit"), texts(unicredit.get("account").get("candidates")));
    assertTrue(unicredit.get("sure").asBoolean());
    JsonNode degiro = files.get(5);
    assertTrue(degiro.get("account").get("fixed").asBoolean());
    assertEquals("Degiro", degiro.get("account").get("name").asString());
    assertEquals(AccountPages.idOf("Degiro"), degiro.get("account").get("id").asString(), "the page it will have");
    assertEquals(0, degiro.get("account").get("candidates").size());
    assertEquals("Conto_Esempio", files.get(6).get("account").get("name").asString(), "named as the import names it");

    // no account
    assertTrue(files.get(7).get("account").isNull());
  }

  @Test
  void theDetectionWritesNothing() throws Exception {
    Account a = register();
    movement(a, "Revolut_Current");
    String rows = "SELECT count(*) FROM {s}.bank_transaction";
    String accounts = "SELECT count(DISTINCT account) FROM {s}.bank_transaction";
    String log = "SELECT count(*) FROM {s}.import_log";
    String trades = "SELECT count(*) FROM {s}.broker_transaction";
    List<Integer> before = List.of(count(a, rows), count(a, accounts), count(a, log), count(a, trades));
    detect(a, ImportFiles.everyKind());
    detectOne(a, "statement.csv", ImportFiles.REVOLUT_WITH_CRYPTO.getBytes(StandardCharsets.UTF_8));
    assertEquals(before, List.of(count(a, rows), count(a, accounts), count(a, log), count(a, trades)));
  }

  @Test
  void tooManyFilesAreRefused() throws Exception {
    Account a = register();
    MockMultipartHttpServletRequestBuilder request = multipart("/api/imports/detect");
    for (int i = 0; i < 61; i++) {
      request.file(new MockMultipartFile("files", i + ".csv", "text/csv", "a,b".getBytes()));
    }
    mvc.perform(request.header("Authorization", a.auth()))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("FILES"));
  }

  /**
   * The history cannot be written (its table gone): every import still answers as before and stays written, the
   * entry is only missing.
   */
  @Test
  void anImportStaysWrittenWhenItsHistoryCannotBe() throws Exception {
    Account a = register();
    jdbc.execute("ALTER TABLE " + a.schema() + ".import_log RENAME TO import_log_away");
    try {
      bankUpload(a, "Unicredit", "unicredit.csv", ImportFiles.UNICREDIT.getBytes(StandardCharsets.UTF_8), null)
          .andExpect(status().isCreated());
      assertEquals(2, count(a, "SELECT count(*) FROM {s}.bank_transaction"));

      MockMultipartFile revolut = new MockMultipartFile("file", "revolut.csv", "text/csv",
          ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8));
      mvc.perform(multipart("/api/imports/revolut/merge").file(revolut).param("newAccount", "Revolut prova")
          .param("dryRun", "false").header("Authorization", a.auth())).andExpect(status().isOk())
          .andExpect(jsonPath("$.added").value(2));
      assertEquals(4, count(a, "SELECT count(*) FROM {s}.bank_transaction"));

      byte[] ledger = com.rondinella.moneymanageapi.crypto.BinanceImporterTests.LEDGER.getBytes(StandardCharsets.UTF_8);
      JsonNode written = JSON.readTree(mvc.perform(multipart("/api/crypto/import")
              .file(new MockMultipartFile("file", "binance.csv", "text/csv", ledger)).param("source", "binance")
              .param("dryRun", "false").header("Authorization", a.auth()))
          .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
      assertTrue(written.get("added").asInt() > 0, written.toString());
      JsonNode again = JSON.readTree(mvc.perform(multipart("/api/crypto/import")
              .file(new MockMultipartFile("file", "binance.csv", "text/csv", ledger)).param("source", "binance")
              .param("dryRun", "true").header("Authorization", a.auth()))
          .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
      assertEquals(0, again.get("fresh").asInt(), "the crypto import was not rolled back");
    } finally {
      jdbc.execute("ALTER TABLE " + a.schema() + ".import_log_away RENAME TO import_log");
    }
    assertEquals(0, recent(a).size(), "the entries are only missing");
  }

  private org.springframework.test.web.servlet.ResultActions bankUpload(Account a, String bank, String name,
                                                                        byte[] bytes, Boolean dryRun) throws Exception {
    MockMultipartHttpServletRequestBuilder request = multipart("/api/banks/transactions/{bank}/upload", bank);
    request.file(new MockMultipartFile("multipartFile", name, "text/csv", bytes));
    if (dryRun != null) {
      request.param("dryRun", dryRun.toString());
    }
    return mvc.perform(request.header("Authorization", a.auth()));
  }

  private JsonNode recent(Account a) throws Exception {
    return JSON.readTree(mvc.perform(get("/api/imports/recent").header("Authorization", a.auth()))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  }

  @Test
  void theBankUploadHasADryRunAndTheRealOneIsInTheHistory() throws Exception {
    Account a = register();
    byte[] unicredit = ImportFiles.UNICREDIT.getBytes(StandardCharsets.UTF_8);
    JsonNode dry = JSON.readTree(bankUpload(a, "Unicredit", "unicredit.csv", unicredit, true)
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertTrue(dry.get("dryRun").asBoolean());
    assertEquals(2, dry.get("rows").asInt());
    assertEquals(0, dry.get("existing").asInt());
    assertEquals(2, dry.get("fresh").asInt());
    assertEquals(List.of("Unicredit"), texts(dry.get("accounts")));
    assertEquals("2026-01-05", dry.get("firstDay").asString());
    assertEquals(0, count(a, "SELECT count(*) FROM {s}.bank_transaction"), "the dry run writes nothing");
    assertEquals(0, recent(a).size(), "a dry run is not in the history");

    // the real one, as before (201 and the rows); then in the history
    bankUpload(a, "Unicredit", "unicredit.csv", unicredit, null).andExpect(status().isCreated())
        .andExpect(jsonPath("$.length()").value(2));
    assertEquals(2, count(a, "SELECT count(*) FROM {s}.bank_transaction"));
    JsonNode entry = recent(a).get(0);
    assertEquals("UNICREDIT", entry.get("kind").asString());
    assertEquals(1, entry.get("files").asInt());
    assertEquals(List.of("unicredit.csv"), texts(entry.get("fileNames")));
    assertEquals("Unicredit", entry.get("account").asString());
    assertEquals(2, entry.get("added").asInt());
    assertEquals(0, entry.get("matched").asInt());
    assertTrue(entry.get("ok").asBoolean());

    // the same file again: a dry run finds it there
    JsonNode again = JSON.readTree(bankUpload(a, "Unicredit", "unicredit.csv", unicredit, true)
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(2, again.get("existing").asInt());
    assertEquals(0, again.get("fresh").asInt());

    // Degiro's account statement: the dry run leaves out what the import leaves out, writes nothing
    byte[] degiro = DegiroFiles.ACCOUNT_IT.getBytes(StandardCharsets.UTF_8);
    JsonNode cash = JSON.readTree(bankUpload(a, "Degiro", "Account.csv", degiro, true)
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(4, cash.get("rows").asInt(), "no exchange rate line, no cash sweep");
    assertEquals(4, cash.get("fresh").asInt());
    assertEquals(2, count(a, "SELECT count(*) FROM {s}.bank_transaction"));
    bankUpload(a, "Degiro", "Account.csv", degiro, false).andExpect(status().isCreated());
    assertEquals(6, count(a, "SELECT count(*) FROM {s}.bank_transaction"));
    bankUpload(a, "Unicredit", "x.csv", "a;b\n1;2\n".getBytes(), true).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("FILE_UNREADABLE"));

    // a Revolut merge: its dry run is not in the history, the real one is, newest first
    MockMultipartFile revolut = new MockMultipartFile("file", "revolut.csv", "text/csv",
        ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8));
    mvc.perform(multipart("/api/imports/revolut/merge").file(revolut).param("newAccount", "Revolut prova")
        .param("dryRun", "true").header("Authorization", a.auth())).andExpect(status().isOk());
    assertEquals(2, recent(a).size());
    mvc.perform(multipart("/api/imports/revolut/merge").file(revolut).param("newAccount", "Revolut prova")
        .param("dryRun", "false").header("Authorization", a.auth())).andExpect(status().isOk())
        .andExpect(jsonPath("$.added").value(2));
    JsonNode history = recent(a);
    assertEquals(3, history.size());
    assertEquals("REVOLUT", history.get(0).get("kind").asString());
    assertEquals("Revolut prova", history.get(0).get("account").asString());
    assertEquals(2, history.get(0).get("added").asInt());
    assertEquals("DEGIRO_CASH", history.get(1).get("kind").asString());
    assertEquals("UNICREDIT", history.get(2).get("kind").asString());
    assertEquals(1, JSON.readTree(mvc.perform(get("/api/imports/recent").param("limit", "1")
        .header("Authorization", a.auth())).andReturn().getResponse().getContentAsString()).size());
  }
}
