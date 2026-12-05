package com.rondinella.moneymanageapi.inboundmail;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * One mail as the Worker sends it to {@code POST /api/inbound-mail} ({@code application/octet-stream}): a line of JSON
 * (UTF-8) with what the mail is, then {@code \n}, then the bytes of the attachments one after the other, in the order
 * and with the sizes of the JSON:
 * <pre>
 * {"v":1,"recipient":"money@...","envelopeFrom":"...","from":"...","subject":"...","authResults":"mx.cloudflare.net; ...",
 *  "attachments":[{"name":"a.pdf","type":"application/pdf","size":123,"sha256":"..."}],
 *  "skipped":[{"name":"photo.jpg","reason":"TYPE"}]}\n&lt;bytes of a.pdf&gt;
 * </pre>
 * The same limits as the Worker are checked again: at most {@link #MAX_FILES} files of {@link #MAX_FILE} bytes,
 * {@link #MAX_TOTAL} in all, only PDF, CSV and XLSX (by name and by content).
 */
public record InboundMessage(String recipient, String envelopeFrom, String from, String subject, String authResults,
                             List<Attachment> attachments, List<Skipped> skipped, String bodySha256) {

  public static final int VERSION = 1;
  public static final int MAX_FILES = 10;
  public static final long MAX_FILE = 10L * 1024 * 1024;
  public static final long MAX_TOTAL = 20L * 1024 * 1024;
  /** the JSON line: names, addresses and the authentication results, never this long */
  public static final int MAX_META = 64 * 1024;
  public static final long MAX_BODY = MAX_TOTAL + MAX_META + 1;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** one attachment; {@code bytes} checked against {@code size} and {@code sha256} */
  public record Attachment(String name, String contentType, long size, String sha256, byte[] bytes) {

    @Override
    public String toString() {
      return "Attachment[size=" + size + "]";
    }
  }

  /** an attachment of the mail the Worker did not send, and why: TYPE, SIZE, COUNT, TOTAL */
  public record Skipped(String name, String reason) {
  }

  /** a request that is not one of the Worker's: 400, nothing else said */
  public static class BadMessage extends Exception {
    public BadMessage(String what) {
      super(what);
    }
  }

  public static InboundMessage parse(byte[] body) throws BadMessage {
    if (body == null || body.length == 0 || body.length > MAX_BODY) {
      throw new BadMessage("size");
    }
    int nl = -1;
    for (int i = 0; i < Math.min(body.length, MAX_META); i++) {
      if (body[i] == '\n') {
        nl = i;
        break;
      }
    }
    if (nl < 0) {
      throw new BadMessage("no meta line");
    }
    JsonNode meta;
    try {
      meta = JSON.readTree(new String(body, 0, nl, StandardCharsets.UTF_8));
    } catch (RuntimeException e) {
      throw new BadMessage("meta not JSON");
    }
    if (meta == null || !meta.isObject() || meta.path("v").asInt(0) != VERSION) {
      throw new BadMessage("version");
    }
    // the signed fields exactly as the Worker signed them: never cut or cleaned here (the signature would no longer
    // match); the JSON line is at most MAX_META anyway
    String recipient = signed(meta, "recipient", 320);
    String envelopeFrom = signed(meta, "envelopeFrom", 320);
    String from = signed(meta, "from", 320);
    String subject = text(meta, "subject", 1000);
    String auth = signed(meta, "authResults", MAX_META);
    if (recipient.isEmpty() || from.isEmpty()) {
      throw new BadMessage("addresses");
    }
    JsonNode list = meta.path("attachments");
    if (!list.isArray() || list.size() > MAX_FILES) {
      throw new BadMessage("attachments");
    }
    List<Attachment> files = new ArrayList<>();
    int offset = nl + 1;
    long total = 0;
    for (JsonNode a : list) {
      long size = a.path("size").asLong(-1);
      String name = text(a, "name", 255);
      if (size < 0 || size > MAX_FILE || name.isEmpty()) {
        throw new BadMessage("attachment size or name");
      }
      total += size;
      if (total > MAX_TOTAL || offset + size > body.length) {
        throw new BadMessage("attachment sizes");
      }
      byte[] bytes = Arrays.copyOfRange(body, offset, (int) (offset + size));
      offset += (int) size;
      String sha = sha256(bytes);
      if (!sha.equals(text(a, "sha256", 64).toLowerCase(Locale.ROOT))) {
        throw new BadMessage("attachment hash");
      }
      files.add(new Attachment(name, text(a, "type", 100), size, sha, bytes));
    }
    if (offset != body.length) {
      throw new BadMessage("trailing bytes");
    }
    List<Skipped> skipped = new ArrayList<>();
    JsonNode sk = meta.path("skipped");
    if (sk.isArray()) {
      for (int i = 0; i < Math.min(sk.size(), 50); i++) {
        skipped.add(new Skipped(text(sk.get(i), "name", 255), text(sk.get(i), "reason", 20)));
      }
    }
    return new InboundMessage(InboundMailSettings.lower(recipient), InboundMailSettings.lower(envelopeFrom),
        InboundMailSettings.lower(from), subject, auth, List.copyOf(files), List.copyOf(skipped), sha256(body));
  }

  /** the kind of file the Worker may send: by the name and by the first bytes */
  public static boolean allowed(String name, byte[] bytes) {
    String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
    if (n.endsWith(".pdf")) {
      return startsWith(bytes, "%PDF-".getBytes(StandardCharsets.US_ASCII));
    }
    if (n.endsWith(".xlsx")) {
      return startsWith(bytes, new byte[] {'P', 'K', 3, 4});
    }
    if (n.endsWith(".csv")) {
      // text: no NUL in the first bytes
      for (int i = 0; i < Math.min(bytes.length, 8192); i++) {
        if (bytes[i] == 0) {
          return false;
        }
      }
      return true;
    }
    return false;
  }

  private static boolean startsWith(byte[] bytes, byte[] magic) {
    if (bytes == null || bytes.length < magic.length) {
      return false;
    }
    for (int i = 0; i < magic.length; i++) {
      if (bytes[i] != magic[i]) {
        return false;
      }
    }
    return true;
  }

  /** a signed field as it is; too long, or an address with control characters: not a mail of the Worker */
  private static String signed(JsonNode node, String field, int max) throws BadMessage {
    JsonNode v = node.get(field);
    String s = v == null || !v.isString() ? "" : v.asString();
    if (s.length() > max || (max <= 320 && s.chars().anyMatch(Character::isISOControl))) {
      throw new BadMessage(field);
    }
    return s;
  }

  private static String text(JsonNode node, String field, int max) {
    JsonNode v = node == null ? null : node.get(field);
    if (v == null || !v.isString()) {
      return "";
    }
    String s = v.asString().replaceAll("\\p{Cntrl}+", " ").strip();
    return s.length() > max ? s.substring(0, max) : s;
  }

  public static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public String toString() {
    return "InboundMessage[files=" + attachments.size() + ", skipped=" + skipped.size() + "]";
  }
}
