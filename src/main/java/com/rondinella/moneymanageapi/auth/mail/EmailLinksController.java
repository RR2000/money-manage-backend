package com.rondinella.moneymanageapi.auth.mail;

import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import com.rondinella.moneymanageapi.auth.api.ApiAccessSettings;
import com.rondinella.moneymanageapi.auth.oidc.OidcLinks;
import com.rondinella.moneymanageapi.auth.oidc.OidcLogin;
import com.rondinella.moneymanageapi.banking.BankingSettings;
import com.rondinella.moneymanageapi.demo.DemoSettings;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

/**
 * Password reset by email and the account's email. The public endpoints (under /api/auth) take tokens and emails in
 * the body, never in the URL (it would end up in the access logs).
 */
@RestController
public class EmailLinksController {

  public record EmailRequest(String email) {
  }

  public record ResetRequest(String token, String password) {
  }

  public record TokenRequest(String token) {
  }

  private final EmailLinks links;
  private final UserRepository users;
  private final BankingSettings banking;
  private final OidcLogin oidc;
  private final OidcLinks oidcLinks;
  private final DemoSettings demo;
  private final ApiAccessSettings api;

  public EmailLinksController(EmailLinks links, UserRepository users, BankingSettings banking, OidcLogin oidc,
                              OidcLinks oidcLinks, DemoSettings demo, ApiAccessSettings api) {
    this.links = links;
    this.users = users;
    this.banking = banking;
    this.oidc = oidc;
    this.oidcLinks = oidcLinks;
    this.demo = demo;
    this.api = api;
  }

  /** Always 202, whether an account has this email or not. */
  @PostMapping("/api/auth/password/forgot")
  public ResponseEntity<Void> forgot(@RequestBody EmailRequest request, HttpServletRequest http) {
    requirePasswordLogin();
    links.requestReset(request.email(), ClientIp.of(http));
    return ResponseEntity.accepted().build();
  }

  /** The new password; the answer says the username to log in with (or the account's email). */
  @PostMapping(path = "/api/auth/password/reset", produces = "application/json")
  public Map<String, String> reset(@RequestBody ResetRequest request) {
    requirePasswordLogin();
    return Map.of("username", links.resetPassword(request.token(), request.password()));
  }

  /** The link of the confirmation email: it works without being logged in (the token is the proof). */
  @PostMapping("/api/auth/email/confirm")
  public ResponseEntity<Void> confirm(@RequestBody TokenRequest request) {
    links.confirmEmail(request.token());
    return ResponseEntity.noContent().build();
  }

  /**
   * The logged-in account: username, confirmed email (null if none), which optional features it has. oidc: the site's
   * single sign-on is on (the settings page offers "Collega a raoulrondinella.dev"); oidcLinked: this account is
   * linked to it; oidcCanUnlink: it can be unlinked (not with AUTH_MODE=oidc, where it is the only way in). demo: a
   * demo sandbox, with expiresAt (when it is removed), demoHours (how long a sandbox lasts) and demoMaxUploadKb (its
   * largest file): the web app shows the demo bar and says why bank, mail and the sign-on are not there. apiAccess:
   * scripts can call the API with a token of the site's identity provider for an account linked to it (ApiTokenFilter).
   */
  @GetMapping(path = "/api/account", produces = "application/json")
  public Map<String, Object> account(@AuthenticationPrincipal UserDetails principal) {
    User user = current(principal);
    Map<String, Object> body = new HashMap<>();
    body.put("username", user.getUsername());
    body.put("email", user.getEmail());
    body.put("emailLinks", links.enabled());
    // open banking: only for the enabled users (the web app shows the banks page only then)
    body.put("banking", banking.enabledFor(user.getId()));
    body.put("oidc", oidc.enabled());
    body.put("oidcLinked", oidc.enabled() && user.getIdpSubject() != null);
    body.put("oidcCanUnlink", oidc.enabled() && oidcLinks.canUnlink(user));
    body.put("apiAccess", api.enabled() && !user.isDemo());
    body.put("demo", user.isDemo());
    if (user.isDemo()) {
      // what goes outside is refused for a sandbox (DemoGuard): the web app does not offer it
      body.put("banking", false);
      body.put("expiresAt", user.getExpiresAt() == null ? null : user.getExpiresAt().toString());
      body.put("demoHours", demo.lifetime().toHours());
      body.put("demoMaxUploadKb", demo.maxUploadKb());
    }
    return body;
  }

  /** Sends a confirmation link to the new email; the account changes only when it is opened. */
  @PostMapping("/api/account/email")
  public ResponseEntity<Void> changeEmail(@AuthenticationPrincipal UserDetails principal,
                                          @RequestBody EmailRequest request, HttpServletRequest http) {
    links.requestEmailChange(current(principal), request.email(), ClientIp.of(http));
    return ResponseEntity.accepted().build();
  }

  /** AUTH_MODE=oidc: passwords are not used, so there is nothing to reset. */
  private void requirePasswordLogin() {
    if (!oidc.passwordLogin()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Password login is off");
    }
  }

  private User current(UserDetails principal) {
    if (principal == null) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    return users.findByUsername(principal.getUsername())
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
  }
}
