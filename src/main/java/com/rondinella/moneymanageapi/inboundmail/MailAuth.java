package com.rondinella.moneymanageapi.inboundmail;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The check of the sender, from the {@code Authentication-Results} header Cloudflare Email Routing puts on top of the
 * mail (RFC 8601; the Worker sends the first one of the message, the one Cloudflare prepended, and signs it). The
 * same rules as the Worker, again here: a mail is taken only when
 * <ul>
 *   <li>the results are Cloudflare's ({@code authserv-id} {@value #CLOUDFLARE});</li>
 *   <li>DMARC is {@code pass}, every DMARC result there is, and its {@code header.from} is the domain of From;</li>
 *   <li>the From domain is aligned: a {@code dkim=pass} whose {@code header.d}, or an {@code spf=pass} whose
 *   {@code smtp.mailfrom}, is that domain or a parent or a subdomain of it (relaxed alignment).</li>
 * </ul>
 */
public final class MailAuth {

  public static final String CLOUDFLARE = "mx.cloudflare.net";

  public enum Verdict { PASS, NO_RESULTS, NOT_CLOUDFLARE, DMARC_NOT_PASS, NOT_ALIGNED }

  /** one result: the method (dkim, spf, dmarc...), its result and its properties ({@code header.d} -> gmail.com) */
  public record Result(String method, String result, Map<String, String> props) {
  }

  private MailAuth() {
  }

  /** the verdict on a mail whose From address is {@code from} */
  public static Verdict check(String authResults, String from) {
    if (authResults == null || authResults.isBlank()) {
      return Verdict.NO_RESULTS;
    }
    String cleaned = stripComments(authResults);
    String[] parts = cleaned.split(";");
    String servId = parts[0].strip().split("\\s+")[0].toLowerCase(Locale.ROOT);
    if (!CLOUDFLARE.equals(servId)) {
      return Verdict.NOT_CLOUDFLARE;
    }
    List<Result> results = new ArrayList<>();
    for (int i = 1; i < parts.length; i++) {
      Result r = result(parts[i]);
      if (r != null) {
        results.add(r);
      }
    }
    String fromDomain = domainOf(from);
    List<Result> dmarc = results.stream().filter(r -> r.method().equals("dmarc")).toList();
    if (fromDomain.isEmpty() || dmarc.isEmpty() || dmarc.stream().anyMatch(r -> !r.result().equals("pass"))) {
      return Verdict.DMARC_NOT_PASS;
    }
    if (dmarc.stream().anyMatch(r -> !fromDomain.equals(domainOf(r.props().get("header.from"))))) {
      return Verdict.NOT_ALIGNED;
    }
    boolean aligned = results.stream().anyMatch(r -> r.result().equals("pass")
        && (r.method().equals("dkim") && aligned(fromDomain, domainOf(r.props().get("header.d")))
        || r.method().equals("spf") && aligned(fromDomain, domainOf(r.props().get("smtp.mailfrom")))));
    return aligned ? Verdict.PASS : Verdict.NOT_ALIGNED;
  }

  /** relaxed alignment: the same domain, or one under the other (never a bare top-level domain) */
  static boolean aligned(String a, String b) {
    if (a.isEmpty() || b.isEmpty() || !a.contains(".") || !b.contains(".")) {
      return false;
    }
    return a.equals(b) || a.endsWith("." + b) || b.endsWith("." + a);
  }

  /** the domain of an address ({@code user@Example.org} -> example.org), or of a bare domain; "" when none */
  static String domainOf(String value) {
    if (value == null) {
      return "";
    }
    String v = value.strip().toLowerCase(Locale.ROOT);
    if (v.startsWith("<") && v.endsWith(">")) {
      v = v.substring(1, v.length() - 1);
    }
    int at = v.lastIndexOf('@');
    String d = at >= 0 ? v.substring(at + 1) : v;
    if (d.endsWith(".")) {
      d = d.substring(0, d.length() - 1);
    }
    return d.matches("[a-z0-9.-]+") ? d : "";
  }

  private static Result result(String part) {
    String[] tokens = part.strip().split("\\s+");
    if (tokens.length == 0 || !tokens[0].contains("=")) {
      return null;
    }
    String[] head = tokens[0].split("=", 2);
    Map<String, String> props = new LinkedHashMap<>();
    for (int i = 1; i < tokens.length; i++) {
      String[] kv = tokens[i].split("=", 2);
      if (kv.length == 2 && kv[0].contains(".")) {
        props.putIfAbsent(kv[0].toLowerCase(Locale.ROOT), unquote(kv[1]));
      }
    }
    return new Result(head[0].toLowerCase(Locale.ROOT), head[1].toLowerCase(Locale.ROOT), props);
  }

  private static String unquote(String s) {
    return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
  }

  /** the (comments) of RFC 5322 removed, nested ones too; a quoted string is kept as it is */
  static String stripComments(String s) {
    StringBuilder out = new StringBuilder(s.length());
    int depth = 0;
    boolean quoted = false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\' && i + 1 < s.length()) {
        if (depth == 0) {
          out.append(c).append(s.charAt(i + 1));
        }
        i++;
      } else if (c == '"' && depth == 0) {
        quoted = !quoted;
        out.append(c);
      } else if (c == '(' && !quoted) {
        depth++;
      } else if (c == ')' && !quoted && depth > 0) {
        depth--;
        out.append(' ');
      } else if (depth == 0) {
        out.append(c == '\r' || c == '\n' || c == '\t' ? ' ' : c);
      }
    }
    return out.toString();
  }
}
