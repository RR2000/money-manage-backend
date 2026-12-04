package com.rondinella.moneymanageapi.inboundmail;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The signature of the Worker on every request: HMAC-SHA256 with the shared secret over
 * <pre>
 * money-mail-v1\n&lt;timestamp&gt;\n&lt;recipient&gt;\n&lt;envelope sender&gt;\n&lt;From&gt;\n&lt;SHA-256 of the auth results&gt;\n&lt;SHA-256 of the body&gt;
 * </pre>
 * (timestamp in Unix seconds, addresses in lower case, hashes in lower-case hex), so the sender and the authentication
 * results are covered on their own and the body (attachments included) by its hash. A request is taken only within
 * {@link #WINDOW} of its timestamp, and only once: a signature seen in the window is a replay.
 */
public final class MailSignature {

  public static final String TIMESTAMP_HEADER = "X-Money-Mail-Timestamp";
  public static final String SIGNATURE_HEADER = "X-Money-Mail-Signature";
  public static final Duration WINDOW = Duration.ofMinutes(5);

  public enum Verdict { OK, MISSING, STALE, BAD, REPLAY }

  private final byte[] key;
  private final Map<String, Instant> seen = new ConcurrentHashMap<>();

  public MailSignature(String secret) {
    this.key = secret.getBytes(StandardCharsets.UTF_8);
  }

  public static String canonical(long timestamp, String recipient, String envelopeFrom, String from, String authResults,
                                 String bodySha256) {
    return String.join("\n", "money-mail-v1", Long.toString(timestamp), InboundMailSettings.lower(recipient),
        InboundMailSettings.lower(envelopeFrom), InboundMailSettings.lower(from),
        InboundMessage.sha256((authResults == null ? "" : authResults).getBytes(StandardCharsets.UTF_8)), bodySha256);
  }

  public String sign(String canonical) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** the timestamp and the signature of the headers, against the message read from the body */
  public Verdict verify(String timestampHeader, String signatureHeader, InboundMessage m, Instant now) {
    if (timestampHeader == null || signatureHeader == null || !timestampHeader.matches("\\d{1,12}")
        || !signatureHeader.matches("[0-9a-fA-F]{64}")) {
      return Verdict.MISSING;
    }
    long ts = Long.parseLong(timestampHeader);
    Instant at = Instant.ofEpochSecond(ts);
    if (at.isBefore(now.minus(WINDOW)) || at.isAfter(now.plus(WINDOW))) {
      return Verdict.STALE;
    }
    String expected = sign(canonical(ts, m.recipient(), m.envelopeFrom(), m.from(), m.authResults(), m.bodySha256()));
    if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
        signatureHeader.toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
      return Verdict.BAD;
    }
    forget(now);
    if (seen.putIfAbsent(expected, at) != null) {
      return Verdict.REPLAY;
    }
    return Verdict.OK;
  }

  private void forget(Instant now) {
    Instant oldest = now.minus(WINDOW.multipliedBy(2));
    for (Iterator<Map.Entry<String, Instant>> it = seen.entrySet().iterator(); it.hasNext(); ) {
      if (it.next().getValue().isBefore(oldest)) {
        it.remove();
      }
    }
  }
}
