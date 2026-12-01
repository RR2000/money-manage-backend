package com.rondinella.moneymanageapi.auth.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * API access with tokens of the site's identity provider (Zitadel): the introspection client of this app, an API
 * application of the provider's project "api" (MONEY_API_CLIENT_ID, MONEY_API_CLIENT_SECRET, MONEY_API_PROJECT_ID),
 * and the issuer of the single sign-on (MONEY_OIDC_ISSUER). Off unless all four are set: then a bearer token that is not
 * one of this app's own login tokens is simply not accepted (401, as before).
 */
@Component
public class ApiAccessSettings {

  private final String issuer;
  private final String clientId;
  private final String clientSecret;
  private final String projectId;
  private final Duration cacheFor;

  public ApiAccessSettings(@Value("${app.oidc.issuer:}") String issuer,
                           @Value("${app.api.client-id:}") String clientId,
                           @Value("${app.api.client-secret:}") String clientSecret,
                           @Value("${app.api.project-id:}") String projectId,
                           @Value("${app.api.cache-seconds:60}") long cacheSeconds) {
    this.issuer = trimSlash(issuer);
    this.clientId = clientId.trim();
    this.clientSecret = clientSecret.trim();
    this.projectId = projectId.trim();
    this.cacheFor = Duration.ofSeconds(Math.max(0, cacheSeconds));
  }

  private static String trimSlash(String value) {
    String v = value == null ? "" : value.trim();
    return v.endsWith("/") ? v.substring(0, v.length() - 1) : v;
  }

  public boolean enabled() {
    return !issuer.isEmpty() && !clientId.isEmpty() && !clientSecret.isEmpty() && !projectId.isEmpty();
  }

  public String issuer() {
    return issuer;
  }

  /** The provider's introspection endpoint (RFC 7662), at Zitadel's fixed path under the issuer. */
  public String introspectionUrl() {
    return issuer + "/oauth/v2/introspect";
  }

  public String clientId() {
    return clientId;
  }

  String clientSecret() {
    return clientSecret;
  }

  public String projectId() {
    return projectId;
  }

  /** How long an introspection result is reused: the most a revoked token keeps working. */
  public Duration cacheFor() {
    return cacheFor;
  }
}
