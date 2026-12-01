package com.rondinella.moneymanageapi.auth.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asks the identity provider what a token is (RFC 7662 token introspection, with this app's API application as the
 * client) and keeps the answer for {@link ApiAccessSettings#cacheFor()}, by the SHA-256 of the token (never the token).
 * Opaque tokens and personal access tokens of the provider both go this way, so revoking a token, a user or a role in
 * the provider counts here within the cache time.
 */
@Component
public class TokenIntrospection {

  private static final Logger log = LoggerFactory.getLogger(TokenIntrospection.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  /** the roles of the project, per project and in general (Zitadel's claims) */
  private static final String ROLES = "urn:zitadel:iam:org:project:roles";
  private static final String PROJECT_ROLES = "urn:zitadel:iam:org:project:%s:roles";
  /** user metadata (values in base64): "acts_for" names the account a machine user works for */
  private static final String METADATA = "urn:zitadel:iam:user:metadata";
  static final String ACTS_FOR = "acts_for";
  private static final int MAX_CACHED = 1000;

  /**
   * An accepted token: who it stands for (the subject at the provider, or the one in acts_for) and its roles in the
   * project. {@code null} in the cache means "not a good token".
   */
  public record Identity(String subject, Set<String> roles) {
  }

  private record Cached(Optional<Identity> identity, long until) {
  }

  /** The provider could not answer (network, 5xx, wrong client credentials): nothing is cached. */
  static class Unavailable extends Exception {
    Unavailable(String message) {
      super(message);
    }
  }

  private final ApiAccessSettings settings;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  public TokenIntrospection(ApiAccessSettings settings) {
    this.settings = settings;
  }

  /** The identity of an active token for this app's project; empty for any other token. */
  public Optional<Identity> identify(String token) throws Unavailable {
    String key = sha256(token);
    long now = System.nanoTime();
    Cached hit = cache.get(key);
    if (hit != null && now - hit.until() < 0) {
      return hit.identity();
    }
    Optional<Identity> identity = check(ask(token));
    if (cache.size() >= MAX_CACHED) {
      cache.values().removeIf(c -> now - c.until() >= 0);
      if (cache.size() >= MAX_CACHED) {
        cache.clear();
      }
    }
    cache.put(key, new Cached(identity, now + settings.cacheFor().toNanos()));
    return identity;
  }

  private JsonNode ask(String token) throws Unavailable {
    String basic = Base64.getEncoder().encodeToString(
        (form(settings.clientId()) + ":" + form(settings.clientSecret())).getBytes(StandardCharsets.UTF_8));
    HttpRequest request = HttpRequest.newBuilder(URI.create(settings.introspectionUrl()))
        .timeout(Duration.ofSeconds(10))
        .header("Authorization", "Basic " + basic)
        .header("Content-Type", "application/x-www-form-urlencoded")
        .header("Accept", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("token=" + form(token) + "&token_type_hint=access_token"))
        .build();
    HttpResponse<String> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      log.warn("Token introspection unreachable ({})", e.getClass().getSimpleName());
      throw new Unavailable("unreachable");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Unavailable("interrupted");
    }
    if (response.statusCode() != 200) {
      // 401: the API application's credentials are wrong (redeploy after a new secret)
      log.warn("Token introspection answered HTTP {}", response.statusCode());
      throw new Unavailable("HTTP " + response.statusCode());
    }
    try {
      return JSON.readTree(response.body());
    } catch (RuntimeException e) {
      log.warn("Token introspection answered something that is not JSON");
      throw new Unavailable("not JSON");
    }
  }

  /** Active, from this issuer, for this project, with a subject: the identity; anything else: empty. */
  Optional<Identity> check(JsonNode answer) {
    if (answer == null || !answer.path("active").asBoolean(false)) {
      return Optional.empty();
    }
    String iss = answer.path("iss").asString("");
    if (!iss.isEmpty() && !iss.equals(settings.issuer())) {
      return Optional.empty();
    }
    if (!audience(answer).contains(settings.projectId())) {
      return Optional.empty();
    }
    String subject = actsFor(answer).orElse(answer.path("sub").asString(""));
    if (subject.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Identity(subject, roles(answer)));
  }

  private static Set<String> audience(JsonNode answer) {
    Set<String> aud = new LinkedHashSet<>();
    JsonNode node = answer.path("aud");
    if (node.isArray()) {
      node.forEach(a -> aud.add(a.asString("")));
    } else if (node.isString()) {
      aud.add(node.asString());
    }
    return aud;
  }

  private Set<String> roles(JsonNode answer) {
    JsonNode node = answer.path(PROJECT_ROLES.formatted(settings.projectId()));
    if (!node.isObject()) {
      node = answer.path(ROLES);
    }
    Set<String> roles = new LinkedHashSet<>();
    if (node.isObject()) {
      roles.addAll(node.propertyNames());
    }
    return roles;
  }

  private static Optional<String> actsFor(JsonNode answer) {
    JsonNode value = answer.path(METADATA).path(ACTS_FOR);
    if (!value.isString()) {
      return Optional.empty();
    }
    try {
      String decoded = new String(Base64.getDecoder().decode(value.asString()), StandardCharsets.UTF_8).trim();
      return decoded.isEmpty() ? Optional.empty() : Optional.of(decoded);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static String form(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static String sha256(String token) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
