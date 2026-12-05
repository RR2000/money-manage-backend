package com.rondinella.moneymanageapi.auth.api;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What an API token may do, by method and path (ApiTokenFilter.refusal). */
class ApiTokenRulesTests {

  private static Optional<String> read(String method, String path) {
    return ApiTokenFilter.refusal(method, path, false);
  }

  private static Optional<String> write(String method, String path) {
    return ApiTokenFilter.refusal(method, path, true);
  }

  @Test
  void readTokensOnlyRead() {
    assertEquals(Optional.empty(), read("GET", "/api/money-accounts/movements/latest"));
    assertEquals(Optional.empty(), read("HEAD", "/api/categories"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/categories"));
    assertEquals(Optional.of("API_READ_ONLY"), read("PUT", "/api/plans/1"));
    assertEquals(Optional.of("API_READ_ONLY"), read("DELETE", "/api/realestate/1"));
    assertEquals(Optional.of("API_READ_ONLY"), read("PATCH", "/api/categories/1"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/banking/sync"));
    // searches with the query in the body: read
    assertEquals(Optional.empty(), read("POST", "/api/money-accounts/movements"));
    assertEquals(Optional.empty(), read("POST", "/api/realestate/estimate"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/realestate/1/changes"));
    assertEquals(Optional.empty(), read("POST", "/api/money-accounts/abc123/movements"));
    // but nothing else under them
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/money-accounts/delete"));
    assertEquals(Optional.of("API_READ_ONLY"), read("PUT", "/api/money-accounts/movements"));
    assertEquals(Optional.of("API_READ_ONLY"), read("DELETE", "/api/money-accounts/abc123/movements"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/money-accounts/abc123/movements/x"));
    // what the files of an upload are: read; an upload, even its dry run (the same path), is not
    assertEquals(Optional.empty(), read("POST", "/api/imports/detect"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/banks/transactions/Unicredit/upload"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/instruments/IE0000000011/prices"));
    assertEquals(Optional.of("API_READ_ONLY"), read("POST", "/api/imports/revolut/merge"));
  }

  @Test
  void writeTokensWrite() {
    assertEquals(Optional.empty(), write("POST", "/api/categories"));
    assertEquals(Optional.empty(), write("DELETE", "/api/realestate/1"));
    assertEquals(Optional.empty(), write("POST", "/api/banking/sync"));
    assertEquals(Optional.empty(), write("GET", "/api/banking/links"));
  }

  @Test
  void whatNeedsALoginIsClosedToEveryToken() {
    for (boolean w : new boolean[] {false, true}) {
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("POST", "/api/account/email", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("POST", "/api/account/oidc-link", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("DELETE", "/api/account/oidc-link", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("GET", "/api/account/anything", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("DELETE", "/api/account", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("POST", "/api/banking/links", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("DELETE", "/api/banking/links/7", w));
      assertEquals(Optional.empty(), ApiTokenFilter.refusal("GET", "/api/account", w));
      // the import by e-mail: its senders and the files waiting
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("GET", "/api/inbound-mail/settings", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("PUT", "/api/inbound-mail/settings", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("GET", "/api/inbound-mail/imports", w));
      assertEquals(Optional.of("API_SESSION_ONLY"),
          ApiTokenFilter.refusal("GET", "/api/inbound-mail/imports/1/files/2", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("DELETE", "/api/inbound-mail/imports/1", w));
      assertEquals(Optional.of("API_SESSION_ONLY"), ApiTokenFilter.refusal("POST", "/api/inbound-mail", w));
    }
  }
}
