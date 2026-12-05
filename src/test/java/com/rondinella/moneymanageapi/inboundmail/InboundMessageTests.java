package com.rondinella.moneymanageapi.inboundmail;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** The request of the Worker: its format, the limits and the signature. Made-up mails only. */
class InboundMessageTests {

  private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

  private static InboundMessage parse(MailRequests.Mail mail) throws Exception {
    return InboundMessage.parse(mail.body());
  }

  @Test
  void theMailAndItsFilesAreRead() throws Exception {
    InboundMessage m = parse(MailRequests.mail().from("Owner@Example.org").file("a.csv", "x,y\n1,2\n")
        .file("b.pdf", "application/pdf", "%PDF-1.4 made up".getBytes(StandardCharsets.US_ASCII))
        .skipped("photo.jpg", "TYPE"));
    assertEquals("owner@example.org", m.from());
    assertEquals(MailRequests.ADDRESS, m.recipient());
    assertEquals(2, m.attachments().size());
    assertEquals("b.pdf", m.attachments().get(1).name());
    assertArrayEquals("x,y\n1,2\n".getBytes(StandardCharsets.UTF_8), m.attachments().get(0).bytes());
    assertEquals(1, m.skipped().size());
    assertFalse(m.toString().contains("a.csv"), "no names in a log line");
  }

  @Test
  void aRequestThatDoesNotAddUpIsRefused() {
    // a size that is not the bytes'
    assertThrows(InboundMessage.BadMessage.class, () -> parse(MailRequests.mail().file("a.csv", "1,2\n").fakeSize(2)));
    // bytes changed after the hash
    byte[] body = MailRequests.mail().file("a.csv", "1,2\n").body();
    body[body.length - 2] = '9';
    assertThrows(InboundMessage.BadMessage.class, () -> InboundMessage.parse(body));
    assertThrows(InboundMessage.BadMessage.class, () -> InboundMessage.parse("not json\nxx".getBytes()));
    assertThrows(InboundMessage.BadMessage.class, () -> InboundMessage.parse(new byte[0]));
  }

  @Test
  void theLimitsOfTheWorkerHoldHereToo() {
    MailRequests.Mail eleven = MailRequests.mail();
    for (int i = 0; i < 11; i++) {
      eleven.file("f" + i + ".csv", "1,2\n");
    }
    assertThrows(InboundMessage.BadMessage.class, () -> parse(eleven));
    byte[] big = new byte[(int) InboundMessage.MAX_FILE + 1];
    assertThrows(InboundMessage.BadMessage.class, () -> parse(MailRequests.mail().file("big.csv", "text/csv", big)));
    byte[] nine = new byte[9 * 1024 * 1024];
    assertThrows(InboundMessage.BadMessage.class, () -> parse(MailRequests.mail().file("a.csv", "text/csv", nine)
        .file("b.csv", "text/csv", nine).file("c.csv", "text/csv", nine)), "more than 20 MB in all");
  }

  @Test
  void onlyPdfCsvAndXlsxByNameAndContent() {
    assertTrue(InboundMessage.allowed("a.PDF", "%PDF-1.7".getBytes()));
    assertFalse(InboundMessage.allowed("a.pdf", "MZ not a pdf".getBytes()));
    assertTrue(InboundMessage.allowed("a.xlsx", new byte[] {'P', 'K', 3, 4, 0}));
    assertFalse(InboundMessage.allowed("a.xlsx", "%PDF-".getBytes()));
    assertTrue(InboundMessage.allowed("a.csv", "a;b\n".getBytes()));
    assertFalse(InboundMessage.allowed("a.csv", new byte[] {'a', 0, 'b'}));
    assertFalse(InboundMessage.allowed("a.exe", "%PDF-".getBytes()));
    assertFalse(InboundMessage.allowed("a.zip", new byte[] {'P', 'K', 3, 4}));
  }

  @Test
  void aValidSignatureIsTakenOnce() throws Exception {
    MailRequests.Mail mail = MailRequests.mail().file("a.csv", "1,2\n");
    MailRequests.Request r = mail.signed(NOW);
    MailSignature sig = new MailSignature(MailRequests.SECRET);
    InboundMessage m = InboundMessage.parse(r.body());
    assertEquals(MailSignature.Verdict.OK, sig.verify(r.timestamp(), r.signature(), m, NOW.plusSeconds(30)));
    assertEquals(MailSignature.Verdict.REPLAY, sig.verify(r.timestamp(), r.signature(), m, NOW.plusSeconds(60)));
  }

  @Test
  void longOrUnusualAuthenticationResultsAreVerifiedAsSigned() throws Exception {
    // many DKIM and ARC results, with a tab inside: checked as the Worker signed them, nothing cut or cleaned
    String auth = MailRequests.AUTH_PASS + ";\tdkim=pass header.d=example.org" + " arc=pass".repeat(1200);
    assertTrue(auth.length() > 8000);
    MailRequests.Request r = MailRequests.mail().auth(auth).file("a.csv", "1,2\n").signed(NOW);
    InboundMessage m = InboundMessage.parse(r.body());
    assertEquals(auth, m.authResults());
    assertEquals(MailSignature.Verdict.OK, new MailSignature(MailRequests.SECRET).verify(r.timestamp(), r.signature(),
        m, NOW));
    // an address longer than an address can be: not a mail of the Worker
    assertThrows(InboundMessage.BadMessage.class, () -> parse(MailRequests.mail().from("a".repeat(320) + "@x.org")
        .file("a.csv", "1,2\n")));
  }

  @Test
  void aSignatureOutsideTheWindowOrWrongIsRefused() throws Exception {
    MailRequests.Mail mail = MailRequests.mail().file("a.csv", "1,2\n");
    MailSignature sig = new MailSignature(MailRequests.SECRET);
    MailRequests.Request old = mail.signed(NOW.minusSeconds(301));
    assertEquals(MailSignature.Verdict.STALE, sig.verify(old.timestamp(), old.signature(),
        InboundMessage.parse(old.body()), NOW));
    MailRequests.Request future = mail.signed(NOW.plusSeconds(301));
    assertEquals(MailSignature.Verdict.STALE, sig.verify(future.timestamp(), future.signature(),
        InboundMessage.parse(future.body()), NOW));
    MailRequests.Request other = mail.signed(NOW, "another-secret-of-somebody-else-0123456789");
    assertEquals(MailSignature.Verdict.BAD, sig.verify(other.timestamp(), other.signature(),
        InboundMessage.parse(other.body()), NOW));
    assertEquals(MailSignature.Verdict.MISSING, sig.verify(null, other.signature(), InboundMessage.parse(other.body()),
        NOW));
    assertEquals(MailSignature.Verdict.MISSING, sig.verify(other.timestamp(), "zz", InboundMessage.parse(other.body()),
        NOW));
  }

  @Test
  void theSignatureCoversTheSenderTheAuthResultsAndTheBody() throws Exception {
    MailSignature sig = new MailSignature(MailRequests.SECRET);
    MailRequests.Request r = MailRequests.mail().file("a.csv", "1,2\n").signed(NOW);
    // the same signature on a body with another From, other auth results, other bytes: refused
    for (MailRequests.Mail changed : new MailRequests.Mail[] {
        MailRequests.mail().from("owner@other.example").file("a.csv", "1,2\n"),
        MailRequests.mail().auth(MailRequests.AUTH_PASS.replace("dkim=pass", "dkim=none")).file("a.csv", "1,2\n"),
        MailRequests.mail().file("a.csv", "1,3\n")}) {
      assertEquals(MailSignature.Verdict.BAD, sig.verify(r.timestamp(), r.signature(),
          InboundMessage.parse(changed.body()), NOW));
    }
    // the canonical string names every part
    String c = MailSignature.canonical(1, "R@x.org", "E@x.org", "F@x.org", "auth", "00");
    assertEquals("money-mail-v1\n1\nr@x.org\ne@x.org\nf@x.org\n"
        + InboundMessage.sha256("auth".getBytes(StandardCharsets.UTF_8)) + "\n00", c);
    // the same vector as the Worker's tests (ferraglia, cloudflare/money-mail): the two sides sign alike
    assertEquals("aa7c94d865bbc45469ba459cbf60f3c255ac640427b63b1c5165003afb14feb4",
        new MailSignature("0123456789abcdef0123456789abcdef").sign(c));
  }
}
