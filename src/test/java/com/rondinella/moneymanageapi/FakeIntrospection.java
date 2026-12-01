package com.rondinella.moneymanageapi;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The token introspection endpoint of the identity provider (Zitadel's path and answers), on a local port, for the
 * API access tests: the test says what each token is ({@link #answer}); unknown tokens are not active. Only the
 * configured API application (Basic, URL-encoded id and secret) may ask; {@link #failing} makes it answer 500.
 */
final class FakeIntrospection {

  static final String CLIENT_ID = "300000001@api";
  static final String CLIENT_SECRET = "test-secret/+=";
  static final String PROJECT_ID = "300000000";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static FakeIntrospection instance;

  private final HttpServer server;
  private final Map<String, Map<String, Object>> answers = new ConcurrentHashMap<>();
  /** the tokens asked about, in order */
  final List<String> asked = new CopyOnWriteArrayList<>();
  volatile boolean failing;

  private FakeIntrospection() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    server.createContext("/oauth/v2/introspect", this::introspect);
    server.start();
  }

  static synchronized FakeIntrospection get() {
    if (instance == null) {
      instance = new FakeIntrospection();
    }
    return instance;
  }

  String issuer() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  void answer(String token, Map<String, Object> answer) {
    answers.put(token, answer);
  }

  /** What Zitadel answers for an active token of the project with these roles (and acts_for, if not null). */
  Map<String, Object> active(String sub, String actsFor, String... roles) {
    Map<String, Object> a = new LinkedHashMap<>();
    a.put("active", true);
    a.put("iss", issuer());
    a.put("sub", sub);
    a.put("aud", List.of(CLIENT_ID, PROJECT_ID));
    a.put("token_type", "Bearer");
    Map<String, Object> roleMap = new LinkedHashMap<>();
    for (String role : roles) {
      roleMap.put(role, Map.of("100000001", "admin.example.org"));
    }
    if (roles.length > 0) {
      a.put("urn:zitadel:iam:org:project:roles", roleMap);
      a.put("urn:zitadel:iam:org:project:" + PROJECT_ID + ":roles", roleMap);
    }
    if (actsFor != null) {
      a.put("urn:zitadel:iam:user:metadata", Map.of("acts_for",
          Base64.getEncoder().encodeToString(actsFor.getBytes(StandardCharsets.UTF_8))));
    }
    return a;
  }

  private void introspect(HttpExchange ex) throws IOException {
    try (ex) {
      String expected = "Basic " + Base64.getEncoder().encodeToString((enc(CLIENT_ID) + ":" + enc(CLIENT_SECRET))
          .getBytes(StandardCharsets.UTF_8));
      if (!"POST".equals(ex.getRequestMethod()) || !expected.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
        reply(ex, 401, Map.of("error", "invalid_client"));
        return;
      }
      Map<String, String> form = new LinkedHashMap<>();
      for (String pair : new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("&")) {
        int i = pair.indexOf('=');
        if (i > 0) {
          form.put(pair.substring(0, i), URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
        }
      }
      String token = form.getOrDefault("token", "");
      asked.add(token);
      if (failing) {
        reply(ex, 500, Map.of("error", "server_error"));
        return;
      }
      reply(ex, 200, answers.getOrDefault(token, Map.of("active", false)));
    }
  }

  private static String enc(String value) {
    return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static void reply(HttpExchange ex, int status, Object body) throws IOException {
    byte[] raw = JSON.writeValueAsBytes(body);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, raw.length);
    ex.getResponseBody().write(raw);
  }
}
