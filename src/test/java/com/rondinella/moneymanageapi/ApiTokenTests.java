package com.rondinella.moneymanageapi;

import com.rondinella.moneymanageapi.auth.AuthService;
import com.rondinella.moneymanageapi.auth.User;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * API access with tokens of the site's identity provider (ApiTokenFilter): a fake introspection endpoint says what
 * each token is. The request runs as the linked account; read-only tokens only read; what needs a login stays closed.
 */
class ApiTokenTests {

  private static final FakeIntrospection IDP = FakeIntrospection.get();

  static void common(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> EmbeddedDb.jdbcUrl(0));
    registry.add("spring.datasource.username", () -> "postgres");
    registry.add("spring.datasource.password", () -> "postgres");
    registry.add("app.oidc.issuer", IDP::issuer);
  }

  static String unique() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  static String opaque() {
    return "tok" + UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
  }

  static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder request, String token) {
    return request.header("Authorization", "Bearer " + token);
  }

  @Nested
  @SpringBootTest(properties = {"app.api.client-id=" + FakeIntrospection.CLIENT_ID,
      "app.api.client-secret=" + FakeIntrospection.CLIENT_SECRET, "app.api.project-id=" + FakeIntrospection.PROJECT_ID,
      "app.auth.max-registrations=10000"})
  @AutoConfigureMockMvc
  class On {

    @Autowired
    MockMvc mvc;
    @Autowired
    AuthService authService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
      common(registry);
    }

    /** an account linked to the provider's person {@code sub}, and a token of that person with these roles */
    private String linkedToken(User[] out, String... roles) {
      String sub = "sub-" + unique();
      out[0] = authService.createAccount("api" + unique(), "password123", null, sub);
      String token = opaque();
      IDP.answer(token, IDP.active(sub, null, roles));
      return token;
    }

    private ResultActions refused(ResultActions result, String code) throws Exception {
      return result.andExpect(status().isForbidden())
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(jsonPath("$.code").value(code));
    }

    @Test
    void aReadTokenReadsTheLinkedAccountOnly() throws Exception {
      User[] user = new User[1];
      String token = linkedToken(user, "api.read");
      mvc.perform(bearer(get("/api/account"), token))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.username").value(user[0].getUsername()))
          .andExpect(jsonPath("$.apiAccess").value(true));
      mvc.perform(bearer(get("/api/categories"), token)).andExpect(status().isOk());
      mvc.perform(bearer(head("/api/account"), token)).andExpect(status().isOk());
      // the movements search takes its query in a POST body: allowed to read
      mvc.perform(bearer(post("/api/money-accounts/movements"), token)
              .contentType(MediaType.APPLICATION_JSON).content("{\"limit\":5}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.items").isArray());
      refused(mvc.perform(bearer(post("/api/categories"), token)
          .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")), "API_READ_ONLY");
      refused(mvc.perform(bearer(delete("/api/categories/1"), token)), "API_READ_ONLY");
      refused(mvc.perform(bearer(post("/api/account/oidc-link"), token)), "API_SESSION_ONLY");
    }

    @Test
    void aWriteTokenWritesButNeverWhatNeedsALogin() throws Exception {
      User[] user = new User[1];
      String token = linkedToken(user, "api.read", "api.write");
      mvc.perform(bearer(post("/api/categories"), token)
              .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"From a script\"}"))
          .andExpect(status().isCreated());
      mvc.perform(bearer(get("/api/categories"), token))
          .andExpect(status().isOk())
          .andExpect(content().string(org.hamcrest.Matchers.containsString("From a script")));
      refused(mvc.perform(bearer(post("/api/account/email"), token)
          .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"x@example.org\"}")), "API_SESSION_ONLY");
      refused(mvc.perform(bearer(post("/api/account/oidc-link"), token)), "API_SESSION_ONLY");
      refused(mvc.perform(bearer(delete("/api/account/oidc-link"), token)), "API_SESSION_ONLY");
      refused(mvc.perform(bearer(post("/api/banking/links"), token)
          .contentType(MediaType.APPLICATION_JSON).content("{}")), "API_SESSION_ONLY");
      refused(mvc.perform(bearer(delete("/api/banking/links/1"), token)), "API_SESSION_ONLY");
      refused(mvc.perform(bearer(put("/api/account"), token)), "API_SESSION_ONLY");
    }

    @Test
    void aReadTokenSeesTheDataTheAccountWroteWithItsLogin() throws Exception {
      // the account's own data, written with its login (its schema), then read with a machine user acting for it
      String human = "human-" + unique();
      User account = authService.createAccount("data" + unique(), "password123", null, human);
      String jwt = authService.tokenFor(account.getUsername());
      mvc.perform(bearer(post("/api/categories"), jwt)
              .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Written with the login\"}"))
          .andExpect(status().isCreated());
      User stranger = authService.createAccount("other" + unique(), "password123", null, "other-" + unique());
      mvc.perform(bearer(post("/api/categories"), authService.tokenFor(stranger.getUsername()))
              .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Somebody else's\"}"))
          .andExpect(status().isCreated());

      String token = opaque();
      IDP.answer(token, IDP.active("machine-" + unique(), human, "api.read"));
      String body = mvc.perform(bearer(get("/api/categories"), token))
          .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertTrue(body.contains("Written with the login"), body);
      assertTrue(!body.contains("Somebody else's"), body);
      // the same answer as the login gets
      String withLogin = mvc.perform(bearer(get("/api/categories"), jwt))
          .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
      assertEquals(withLogin, body);
    }

    @Test
    void aMachineUserActsForTheAccountNamedInItsMetadata() throws Exception {
      String raoul = "human-" + unique();
      User account = authService.createAccount("own" + unique(), "password123", null, raoul);
      String token = opaque();
      IDP.answer(token, IDP.active("machine-" + unique(), raoul, "api.read"));
      mvc.perform(bearer(get("/api/account"), token))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.username").value(account.getUsername()));
    }

    @Test
    void badTokensGetTheUsual401() throws Exception {
      User[] user = new User[1];
      String good = linkedToken(user, "api.read");
      Map<String, Object> answer = IDP.active(user[0].getIdpSubject(), null, "api.read");
      // not active (expired, revoked, user deactivated) or never issued
      String inactive = opaque();
      IDP.answer(inactive, Map.of("active", false));
      // another project, another issuer
      String otherProject = opaque();
      Map<String, Object> other = new java.util.LinkedHashMap<>(answer);
      other.put("aud", java.util.List.of("999@other", "999"));
      IDP.answer(otherProject, other);
      String otherIssuer = opaque();
      Map<String, Object> foreign = new java.util.LinkedHashMap<>(answer);
      foreign.put("iss", "https://auth.example.org");
      IDP.answer(otherIssuer, foreign);
      for (String token : new String[] {inactive, opaque(), otherProject, otherIssuer}) {
        mvc.perform(bearer(get("/api/account"), token))
            .andExpect(status().isUnauthorized())
            .andExpect(content().string(""));
      }
      mvc.perform(get("/api/account")).andExpect(status().isUnauthorized()).andExpect(content().string(""));
      mvc.perform(bearer(get("/api/account"), good)).andExpect(status().isOk());
    }

    @Test
    void noRoleOrNoLinkedAccountIs403() throws Exception {
      User[] user = new User[1];
      String noRole = linkedToken(user);
      refused(mvc.perform(bearer(get("/api/account"), noRole)), "API_NO_ROLE");
      String nobody = opaque();
      IDP.answer(nobody, IDP.active("nobody-" + unique(), null, "api.read", "api.write"));
      refused(mvc.perform(bearer(get("/api/account"), nobody)), "API_NO_ACCOUNT");
    }

    @Test
    void theAnswerIsKeptForAWhileAndAFailureIsNot() throws Exception {
      User[] user = new User[1];
      String token = linkedToken(user, "api.read");
      int before = count(token);
      mvc.perform(bearer(get("/api/account"), token)).andExpect(status().isOk());
      mvc.perform(bearer(get("/api/categories"), token)).andExpect(status().isOk());
      assertEquals(before + 1, count(token), "asked once, then from the cache");

      String later = linkedToken(user, "api.read");
      IDP.failing = true;
      try {
        mvc.perform(bearer(get("/api/account"), later)).andExpect(status().isUnauthorized());
      } finally {
        IDP.failing = false;
      }
      mvc.perform(bearer(get("/api/account"), later)).andExpect(status().isOk());
    }

    @Test
    void ourOwnLoginTokensDoNotGoToTheProvider() throws Exception {
      User account = authService.createAccount("jwt" + unique(), "password123", null);
      String jwt = authService.tokenFor(account.getUsername());
      mvc.perform(bearer(get("/api/account"), jwt))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.username").value(account.getUsername()));
      mvc.perform(bearer(post("/api/categories"), jwt)
          .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")).andExpect(status().isCreated());
      String broken = jwt.substring(0, jwt.length() - 3) + "abc";
      mvc.perform(bearer(get("/api/account"), broken)).andExpect(status().isUnauthorized());
      assertTrue(IDP.asked.stream().noneMatch(t -> t.equals(jwt) || t.equals(broken)), "JWTs are never introspected");
    }

    private int count(String token) {
      return (int) IDP.asked.stream().filter(token::equals).count();
    }
  }

  /** No cache: what changes at the provider (a token revoked, a user deactivated) counts at once. */
  @Nested
  @SpringBootTest(properties = {"app.api.client-id=" + FakeIntrospection.CLIENT_ID,
      "app.api.client-secret=" + FakeIntrospection.CLIENT_SECRET, "app.api.project-id=" + FakeIntrospection.PROJECT_ID,
      "app.api.cache-seconds=0"})
  @AutoConfigureMockMvc
  class Revoked {

    @Autowired
    MockMvc mvc;
    @Autowired
    AuthService authService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
      common(registry);
    }

    @Test
    void aRevokedTokenStopsWorking() throws Exception {
      String sub = "sub-" + unique();
      authService.createAccount("rev" + unique(), "password123", null, sub);
      String token = opaque();
      IDP.answer(token, IDP.active(sub, null, "api.read"));
      mvc.perform(bearer(get("/api/account"), token)).andExpect(status().isOk());
      IDP.answer(token, Map.of("active", false));
      mvc.perform(bearer(get("/api/account"), token)).andExpect(status().isUnauthorized());
    }
  }

  /** Not configured (prod today): a token that is not ours is a 401, and nobody is asked. */
  @Nested
  @SpringBootTest
  @AutoConfigureMockMvc
  class Off {

    @Autowired
    MockMvc mvc;
    @Autowired
    AuthService authService;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
      common(registry);
    }

    @Test
    void providerTokensAreNotAccepted() throws Exception {
      String sub = "sub-" + unique();
      User account = authService.createAccount("off" + unique(), "password123", null, sub);
      String token = opaque();
      IDP.answer(token, IDP.active(sub, null, "api.read", "api.write"));
      mvc.perform(bearer(get("/api/account"), token)).andExpect(status().isUnauthorized());
      assertTrue(IDP.asked.stream().noneMatch(token::equals));
      mvc.perform(bearer(get("/api/account"), authService.tokenFor(account.getUsername())))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.apiAccess").value(false));
    }
  }
}
