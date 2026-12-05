package com.rondinella.moneymanageapi.inboundmail;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Requests of the mail Worker, made up and signed in the tests as the Worker signs them. No real data. */
public final class MailRequests {

  public static final String SECRET = "test-secret-of-the-mail-worker-0123456789";
  public static final String ADDRESS = "money@example.org";
  public static final String OWNER = "owner@example.org";
  public static final String AUTH_PASS = MailAuthTests.PASS;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record File(String name, String type, byte[] bytes) {
  }

  public record Request(byte[] body, String timestamp, String signature) {
  }

  /** a builder: by default a mail of OWNER to ADDRESS that passed DMARC, without attachments */
  public static final class Mail {
    String recipient = ADDRESS;
    String envelopeFrom = OWNER;
    String from = OWNER;
    /** a subject of its own: two mails made in the same second are two requests, not a replay */
    String subject = "Estratti di prova " + java.util.UUID.randomUUID().toString().substring(0, 8);
    String auth = AUTH_PASS;
    final List<File> files = new ArrayList<>();
    final List<String[]> skipped = new ArrayList<>();
    /** a size in the JSON other than the bytes' (a lie) */
    Long fakeSize;

    public Mail from(String from) {
      this.from = from;
      this.envelopeFrom = from;
      return this;
    }

    public Mail auth(String auth) {
      this.auth = auth;
      return this;
    }

    public Mail recipient(String recipient) {
      this.recipient = recipient;
      return this;
    }

    public Mail file(String name, String type, byte[] bytes) {
      files.add(new File(name, type, bytes));
      return this;
    }

    public Mail file(String name, String text) {
      return file(name, "text/csv", text.getBytes(StandardCharsets.UTF_8));
    }

    public Mail skipped(String name, String reason) {
      skipped.add(new String[] {name, reason});
      return this;
    }

    public Mail fakeSize(long size) {
      this.fakeSize = size;
      return this;
    }

    public byte[] body() {
      ObjectNode meta = JSON.createObjectNode();
      meta.put("v", 1);
      meta.put("recipient", recipient);
      meta.put("envelopeFrom", envelopeFrom);
      meta.put("from", from);
      meta.put("subject", subject);
      meta.put("authResults", auth);
      ArrayNode list = meta.putArray("attachments");
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      for (File f : files) {
        ObjectNode a = list.addObject();
        a.put("name", f.name());
        a.put("type", f.type());
        a.put("size", fakeSize != null ? fakeSize : f.bytes().length);
        a.put("sha256", InboundMessage.sha256(f.bytes()));
      }
      ArrayNode sk = meta.putArray("skipped");
      for (String[] s : skipped) {
        sk.addObject().put("name", s[0]).put("reason", s[1]);
      }
      out.writeBytes(meta.toString().getBytes(StandardCharsets.UTF_8));
      out.write('\n');
      files.forEach(f -> out.writeBytes(f.bytes()));
      return out.toByteArray();
    }

    public Request signed(Instant at) {
      return signed(at, SECRET);
    }

    public Request signed(Instant at, String secret) {
      byte[] body = body();
      long ts = at.getEpochSecond();
      String sig = new MailSignature(secret).sign(MailSignature.canonical(ts, recipient, envelopeFrom, from, auth,
          InboundMessage.sha256(body)));
      return new Request(body, Long.toString(ts), sig);
    }
  }

  public static Mail mail() {
    return new Mail();
  }

  private MailRequests() {
  }
}
