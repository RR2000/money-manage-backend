package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.auth.mail.Mailer;
import com.rondinella.moneymanageapi.imports.ImportFiles;
import com.rondinella.moneymanageapi.inboundmail.InboundMail;
import com.rondinella.moneymanageapi.inboundmail.MailImports;
import com.rondinella.moneymanageapi.inboundmail.MailRequests;
import com.rondinella.moneymanageapi.inboundmail.MailSignature;
import com.rondinella.moneymanageapi.pension.PensionStatementFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Import by e-mail end to end, with made-up mails and files and the mail sender mocked: the Worker's request (signature,
 * replay, sender, DMARC, alignment, attachments, limits), the files waiting with nothing written, the page's write
 * through the import endpoint, the bytes deleted on confirm, discard and expiry, the replies, the settings.
 */
@SpringBootTest(properties = {
    "app.inbound-mail.secret=" + MailRequests.SECRET, "app.inbound-mail.user=" + InboundMailTests.OWNER_ID,
    "app.inbound-mail.address=" + MailRequests.ADDRESS, "app.inbound-mail.senders=" + MailRequests.OWNER,
    "app.inbound-mail.expiry-cron=-",
    "app.mail.host=smtp.example.org", "app.mail.username=user", "app.mail.password=secret",
    "app.mail.from=noreply@example.org", "app.web-url=https://money.example.org/",
    "app.auth.max-registrations=10000"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class InboundMailTests {

  static final long OWNER_ID = 900001;
  private static final String SCHEMA = "u" + OWNER_ID;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  MockMvc mvc;
  @Autowired
  JdbcTemplate jdbc;
  @Autowired
  PasswordEncoder passwords;
  @Autowired
  MailImports imports;
  @Autowired
  InboundMail inbound;
  @MockitoBean
  Mailer mailer;

  private String auth;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
  }

  /** the one user of the import address (a fixed id, as in the environment), logged in; no mails left */
  @BeforeEach
  void owner() throws Exception {
    jdbc.update("INSERT INTO public.users (id, username, password, role) VALUES (?, 'mailowner', ?, 'USER') "
        + "ON CONFLICT (id) DO NOTHING", OWNER_ID, passwords.encode("password123"));
    String json = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"mailowner\",\"password\":\"password123\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    auth = "Bearer " + JSON.readTree(json).get("token").asString();
    mvc.perform(get("/api/inbound-mail/settings").header("Authorization", auth)).andExpect(status().isOk());
    jdbc.update("DELETE FROM " + SCHEMA + ".inbound_mail");
    jdbc.update("DELETE FROM " + SCHEMA + ".bank_transaction");
    jdbc.update("UPDATE " + SCHEMA + ".inbound_mail_settings SET senders = ?, language = 'it', done_mail = TRUE",
        MailRequests.OWNER);
  }

  private ResultActions send(MailRequests.Request r) throws Exception {
    return mvc.perform(post("/api/inbound-mail").contentType(MediaType.APPLICATION_OCTET_STREAM).content(r.body())
        .header(MailSignature.TIMESTAMP_HEADER, r.timestamp()).header(MailSignature.SIGNATURE_HEADER, r.signature()));
  }

  private String result(MailRequests.Request r, int status) throws Exception {
    return JSON.readTree(send(r).andExpect(status().is(status)).andReturn().getResponse().getContentAsString())
        .get("result").asString();
  }

  private int count(String table) {
    return jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + "." + table, Integer.class);
  }

  /** the check runs after the answer: wait until no mail is RECEIVED */
  private void checked() throws InterruptedException {
    for (int i = 0; i < 300; i++) {
      if (jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + ".inbound_mail WHERE state = 'RECEIVED'",
          Integer.class) == 0) {
        return;
      }
      Thread.sleep(100);
    }
    fail("the check did not end");
  }

  private JsonNode pending() throws Exception {
    return JSON.readTree(mvc.perform(get("/api/inbound-mail/imports").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("mails");
  }

  @Test
  void aMailWaitsUntilTheUserImportsItsFilesThenItsBytesGo(CapturedOutput output) throws Exception {
    String request = result(MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT)
        .file("unicredit.csv", ImportFiles.UNICREDIT)
        .file("photo.png", "image/png", ImportFiles.png())
        .skipped("archive.zip", "TYPE").signed(Instant.now()), 202);
    assertEquals("ACCEPTED", request);
    checked();
    // nothing written to the accounts
    assertEquals(0, count("bank_transaction"));
    JsonNode mails = pending();
    assertEquals(1, mails.size());
    JsonNode mail = mails.get(0);
    assertTrue(mail.get("checked").asBoolean());
    assertEquals(MailRequests.OWNER, mail.get("sender").asString());
    assertEquals(2, mail.get("files").size(), "the PNG is not taken");
    JsonNode revolut = mail.get("files").get(0);
    assertEquals("revolut.csv", revolut.get("name").asString());
    assertEquals("REVOLUT", revolut.get("kind").asString());
    assertEquals("NEW", revolut.get("outcome").asString());
    assertEquals(2, revolut.get("fresh").asInt());
    assertEquals("PENDING", revolut.get("status").asString());
    assertEquals("UNICREDIT", mail.get("files").get(1).get("kind").asString());
    assertTrue(mail.get("skipped").toString().contains("archive.zip"));
    assertTrue(mail.get("skipped").toString().contains("photo.png"));

    // the reply: to the sender, in Italian, with the files, the kinds and the link
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("file ricevuti (2)"),
        argThat(t -> t.contains("revolut.csv") && t.contains("Revolut: estratto conto (CSV)") && t.contains("2 nuovi")
            && t.contains("https://money.example.org/import") && t.contains("archive.zip")));

    // the page takes the file and imports it with the endpoint of its kind, as an upload
    long mailId = mail.get("id").asLong();
    long fileId = revolut.get("id").asLong();
    byte[] bytes = mvc.perform(get("/api/inbound-mail/imports/" + mailId + "/files/" + fileId)
        .header("Authorization", auth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    assertArrayEquals(ImportFiles.REVOLUT.getBytes(StandardCharsets.UTF_8), bytes);
    mvc.perform(multipart("/api/imports/revolut/merge").file(new MockMultipartFile("file", "revolut.csv", "text/csv",
            bytes)).param("newAccount", "Revolut").param("dryRun", "false").header("Authorization", auth))
        .andExpect(status().isOk());
    assertEquals(2, count("bank_transaction"));
    mvc.perform(post("/api/inbound-mail/imports/" + mailId + "/files/" + fileId + "/imported")
        .contentType(MediaType.APPLICATION_JSON).content("{\"added\":2}").header("Authorization", auth))
        .andExpect(status().isNoContent());
    // the bytes are gone at once: only name, size and fingerprint stay
    mvc.perform(get("/api/inbound-mail/imports/" + mailId + "/files/" + fileId).header("Authorization", auth))
        .andExpect(status().isNotFound());
    assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + ".inbound_mail_file WHERE id = ? "
        + "AND bytes IS NULL AND status = 'IMPORTED' AND sha256 IS NOT NULL AND size > 0", Integer.class, fileId));
    // twice: nothing to do
    mvc.perform(post("/api/inbound-mail/imports/" + mailId + "/files/" + fileId + "/imported")
        .header("Authorization", auth)).andExpect(status().isNotFound());

    // the other file discarded: the mail is done, the "done" mail goes once
    long other = mail.get("files").get(1).get("id").asLong();
    mvc.perform(post("/api/inbound-mail/imports/" + mailId + "/files/" + other + "/discard")
        .header("Authorization", auth)).andExpect(status().isNoContent());
    assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + ".inbound_mail_file WHERE bytes IS NOT NULL",
        Integer.class));
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("importazione fatta"),
        argThat(t -> t.contains("revolut.csv: importato, 2 aggiunti") && t.contains("unicredit.csv: scartato")));
    assertEquals(0, pending().size());

    // the logs of the server (not the requests MockMvc prints): no file names, no sender, nothing of the files
    String log = String.join(" | ", output.getAll().lines().filter(l -> l.contains("--- [money-manage-backend]"))
        .toList());
    assertTrue(log.contains("Import by e-mail"));
    for (String secret : new String[] {"revolut.csv", "unicredit.csv", "Negozio Esempio", "PAGAMENTO ESEMPIO",
        MailRequests.OWNER}) {
      assertFalse(log.contains(secret), "in the log: " + secret);
    }
  }

  @Test
  void aWrongOrMissingSignatureIsRefusedAndNothingKept() throws Exception {
    MailRequests.Mail mail = MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT);
    assertEquals("SIGNATURE", result(mail.signed(Instant.now(), "another-secret-of-somebody-else-0123456789"), 401));
    MailRequests.Request good = mail.signed(Instant.now());
    assertEquals("SIGNATURE", result(new MailRequests.Request(good.body(), good.timestamp(), null), 401));
    // a body changed after the signature
    byte[] changed = good.body().clone();
    changed[changed.length - 3] ^= 1;
    int status = send(new MailRequests.Request(changed, good.timestamp(), good.signature())).andReturn().getResponse()
        .getStatus();
    assertTrue(status == 400 || status == 401, "refused: " + status);
    assertEquals(0, count("inbound_mail"));
    verifyNoInteractions(mailer);
  }

  @Test
  void aReplayedOrOldRequestIsRefused() throws Exception {
    MailRequests.Request r = MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now());
    assertEquals("ACCEPTED", result(r, 202));
    assertEquals("REPLAY", result(r, 409));
    checked();
    assertEquals(1, count("inbound_mail"));
    MailRequests.Request old = MailRequests.mail().file("unicredit.csv", ImportFiles.UNICREDIT)
        .signed(Instant.now().minusSeconds(6 * 60));
    assertEquals("SIGNATURE", result(old, 401));
    assertEquals(1, count("inbound_mail"));
  }

  @Test
  void anUnknownSenderIsDroppedSilently() throws Exception {
    assertEquals("DROPPED", result(MailRequests.mail().from("stranger@example.org")
        .file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202));
    assertEquals(0, count("inbound_mail"));
    Thread.sleep(300);
    verifyNoInteractions(mailer);
  }

  @Test
  void dmarcNotPassingOrAFromNotAlignedIsDroppedEvenFromTheOwner() throws Exception {
    assertEquals("DROPPED", result(MailRequests.mail().auth(MailRequests.AUTH_PASS.replace("dmarc=pass", "dmarc=fail"))
        .file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202));
    assertEquals("DROPPED", result(MailRequests.mail()
        .auth(MailRequests.AUTH_PASS.replace("header.from=example.org", "header.from=other.example"))
        .file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202));
    assertEquals("DROPPED", result(MailRequests.mail()
        .auth(MailRequests.AUTH_PASS.replace("mx.cloudflare.net;", "mx.evil.example;"))
        .file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202));
    assertEquals("DROPPED", result(MailRequests.mail().recipient("other@example.org")
        .file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202));
    assertEquals(0, count("inbound_mail"));
    Thread.sleep(300);
    verifyNoInteractions(mailer);
  }

  @Test
  void aPensionFundStatementIsCheckedWithTheFundsOwnDryRun() throws Exception {
    assertEquals("ACCEPTED", result(MailRequests.mail()
        .file("pension-2022.pdf", "application/pdf", PensionStatementFixtures.statement2022())
        .signed(Instant.now()), 202));
    checked();
    assertEquals(0, count("pension_fund"), "nothing written");
    JsonNode file = pending().get(0).get("files").get(0);
    assertEquals("PENSION_FUND_STATEMENT", file.get("kind").asString());
    assertEquals(5, file.get("fresh").asInt());
    assertEquals(0, file.get("look").asInt());
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("file ricevuti (1)"),
        contains("Estratto del fondo pensione (PDF)"));
  }

  @Test
  void noAttachmentOrNoneMoneyCanImportKeepsNothingAndSaysSo() throws Exception {
    assertEquals("NOTHING", result(MailRequests.mail().skipped("photo.jpg", "TYPE").signed(Instant.now()), 202));
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("nessun file"), contains("photo.jpg"));
    assertEquals("ACCEPTED", result(MailRequests.mail().file("notes.csv", "hello world\nnot an export\n")
        .signed(Instant.now()), 202));
    checked();
    assertEquals(0, count("inbound_mail"), "an unknown file is not kept");
    verify(mailer, timeout(5000).times(2)).send(eq(MailRequests.OWNER), contains("nessun file"), anyString());
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), anyString(), contains("notes.csv"));
  }

  @Test
  void theLimitsOfTheAttachmentsAreCheckedAgain() throws Exception {
    MailRequests.Mail eleven = MailRequests.mail();
    for (int i = 0; i < 11; i++) {
      eleven.file("f" + i + ".csv", ImportFiles.UNICREDIT);
    }
    assertEquals("BAD_REQUEST", result(eleven.signed(Instant.now()), 400));
    // a "PDF" that is not one is not taken
    assertEquals("NOTHING", result(MailRequests.mail().file("statement.pdf", "application/pdf",
        "MZ made up".getBytes(StandardCharsets.US_ASCII)).signed(Instant.now()), 202));
    assertEquals(0, count("inbound_mail"));
  }

  @Test
  void filesPastSevenDaysAndDiscardedMailsLoseTheirBytes() throws Exception {
    result(MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202);
    result(MailRequests.mail().file("unicredit.csv", ImportFiles.UNICREDIT).signed(Instant.now()), 202);
    checked();
    JsonNode mails = pending();
    assertEquals(2, mails.size());
    // the older one expires
    long first = mails.get(1).get("id").asLong();
    jdbc.update("UPDATE " + SCHEMA + ".inbound_mail SET expires_at = now() - interval '1 minute' WHERE id = ?", first);
    imports.expire();
    assertEquals("EXPIRED", jdbc.queryForObject("SELECT status FROM " + SCHEMA + ".inbound_mail_file WHERE mail_id = ? "
        + "AND bytes IS NULL", String.class, first));
    // the other is discarded as a whole
    long second = mails.get(0).get("id").asLong();
    mvc.perform(delete("/api/inbound-mail/imports/" + second).header("Authorization", auth))
        .andExpect(status().isNoContent());
    assertEquals("DISCARDED", jdbc.queryForObject("SELECT status FROM " + SCHEMA + ".inbound_mail_file WHERE mail_id = ? "
        + "AND bytes IS NULL", String.class, second));
    assertEquals(0, pending().size());
    assertEquals(0, count("bank_transaction"));
  }

  @Test
  void discardingTheRestAfterAnImportSendsTheDoneMail() throws Exception {
    result(MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT).file("unicredit.csv", ImportFiles.UNICREDIT)
        .signed(Instant.now()), 202);
    checked();
    JsonNode mail = pending().get(0);
    long mailId = mail.get("id").asLong();
    mvc.perform(post("/api/inbound-mail/imports/" + mailId + "/files/" + mail.get("files").get(0).get("id").asLong()
            + "/imported").contentType(MediaType.APPLICATION_JSON).content("{\"added\":2}").header("Authorization", auth))
        .andExpect(status().isNoContent());
    mvc.perform(delete("/api/inbound-mail/imports/" + mailId).header("Authorization", auth))
        .andExpect(status().isNoContent());
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("importazione fatta"),
        argThat(t -> t.contains("revolut.csv: importato, 2 aggiunti") && t.contains("unicredit.csv: scartato")));
  }

  @Test
  void aMailLeftUncheckedByARestartIsCheckedAtStartup() throws Exception {
    result(MailRequests.mail().file("revolut.csv", ImportFiles.REVOLUT).signed(Instant.now()), 202);
    checked();
    long mailId = pending().get(0).get("id").asLong();
    // as if the server had stopped before the check
    jdbc.update("UPDATE " + SCHEMA + ".inbound_mail SET state = 'RECEIVED' WHERE id = ?", mailId);
    jdbc.update("UPDATE " + SCHEMA + ".inbound_mail_file SET kind = NULL, outcome = NULL WHERE mail_id = ?", mailId);
    assertFalse(pending().get(0).get("checked").asBoolean());
    inbound.checkLeftovers();
    checked();
    JsonNode file = pending().get(0).get("files").get(0);
    assertEquals("REVOLUT", file.get("kind").asString());
    assertEquals("NEW", file.get("outcome").asString());
  }

  @Test
  void theSettingsAreTheOwnersAndOnlyTheirs() throws Exception {
    JsonNode s = JSON.readTree(mvc.perform(get("/api/inbound-mail/settings").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    assertEquals(MailRequests.ADDRESS, s.get("address").asString());
    assertEquals(MailRequests.OWNER, s.get("senders").get(0).asString());
    mvc.perform(put("/api/inbound-mail/settings").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
            .content("{\"senders\":[\"Owner@Example.org\",\"second@example.net\"],\"language\":\"en\",\"doneMail\":false}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.senders[1]").value("second@example.net"))
        .andExpect(jsonPath("$.language").value("en")).andExpect(jsonPath("$.doneMail").value(false));
    mvc.perform(put("/api/inbound-mail/settings").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
        .content("{\"senders\":[\"not an address\"]}")).andExpect(status().isBadRequest());
    mvc.perform(put("/api/inbound-mail/settings").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
        .content("{\"language\":\"de\"}")).andExpect(status().isBadRequest());
    // 20 long addresses do not fit the column: 400, not a database error
    StringBuilder many = new StringBuilder("{\"senders\":[");
    for (int i = 0; i < 20; i++) {
      many.append(i == 0 ? "" : ",").append('"').append("a".repeat(200)).append(i).append("@example.org\"");
    }
    mvc.perform(put("/api/inbound-mail/settings").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
        .content(many.append("]}").toString())).andExpect(status().isBadRequest());
    // the reply follows the language
    result(MailRequests.mail().skipped("photo.jpg", "TYPE").signed(Instant.now()), 202);
    verify(mailer, timeout(5000)).send(eq(MailRequests.OWNER), contains("no file to import"), anyString());

    // anybody else: the feature is not there
    String name = "im" + UUID.randomUUID().toString().substring(0, 8);
    String json = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"" + name + "\",\"password\":\"password123\"}"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    String other = "Bearer " + JSON.readTree(json).get("token").asString();
    mvc.perform(get("/api/inbound-mail/imports").header("Authorization", other)).andExpect(status().isNotFound());
    mvc.perform(get("/api/inbound-mail/settings").header("Authorization", other)).andExpect(status().isNotFound());
    mvc.perform(get("/api/inbound-mail/imports")).andExpect(status().isUnauthorized());
  }
}
