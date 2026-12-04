package com.rondinella.moneymanageapi.inboundmail;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The sender checks on Cloudflare's Authentication-Results: made-up headers and addresses. */
class MailAuthTests {

  static final String PASS = "mx.cloudflare.net; dkim=pass header.d=example.org header.s=s1 header.b=AbCd; "
      + "dmarc=pass (p=none sp=none) header.from=example.org; spf=pass (mx.cloudflare.net: domain of "
      + "owner@example.org designates 192.0.2.1 as permitted sender) smtp.mailfrom=owner@example.org; arc=none "
      + "smtp.remote-ip=192.0.2.1";

  @Test
  void aMailThatPassesDmarcWithAnAlignedFromIsTaken() {
    assertEquals(MailAuth.Verdict.PASS, MailAuth.check(PASS, "owner@example.org"));
    assertEquals(MailAuth.Verdict.PASS, MailAuth.check(PASS, "Owner@Example.ORG"));
    // only DKIM aligned (a forwarder changed the envelope): still aligned
    assertEquals(MailAuth.Verdict.PASS, MailAuth.check(PASS.replace("smtp.mailfrom=owner@example.org",
        "smtp.mailfrom=bounce@forwarder.example.net"), "owner@example.org"));
    // relaxed alignment: a subdomain signs
    assertEquals(MailAuth.Verdict.PASS, MailAuth.check(PASS.replace("header.d=example.org", "header.d=mail.example.org")
        .replace("spf=pass", "spf=fail"), "owner@example.org"));
  }

  @Test
  void dmarcThatDoesNotPassIsRefused() {
    for (String result : new String[] {"fail", "none", "temperror", "permerror", "quarantine"}) {
      assertEquals(MailAuth.Verdict.DMARC_NOT_PASS, MailAuth.check(PASS.replace("dmarc=pass", "dmarc=" + result),
          "owner@example.org"), result);
    }
    // no DMARC result at all
    assertEquals(MailAuth.Verdict.DMARC_NOT_PASS, MailAuth.check(
        "mx.cloudflare.net; dkim=pass header.d=example.org; spf=pass smtp.mailfrom=owner@example.org",
        "owner@example.org"));
    // two results, one failing
    assertEquals(MailAuth.Verdict.DMARC_NOT_PASS, MailAuth.check(PASS + "; dmarc=fail header.from=example.org",
        "owner@example.org"));
  }

  @Test
  void aFromThatIsNotAlignedIsRefused() {
    // DMARC passed for another domain than the From the Worker read
    assertEquals(MailAuth.Verdict.NOT_ALIGNED, MailAuth.check(PASS, "owner@other.example"));
    // DMARC says pass, but neither DKIM nor SPF passed for the From domain
    assertEquals(MailAuth.Verdict.NOT_ALIGNED, MailAuth.check(PASS.replace("header.d=example.org", "header.d=evil.example")
        .replace("smtp.mailfrom=owner@example.org", "smtp.mailfrom=x@evil.example"), "owner@example.org"));
    assertEquals(MailAuth.Verdict.NOT_ALIGNED, MailAuth.check(PASS.replace("dkim=pass", "dkim=fail")
        .replace("spf=pass", "spf=softfail"), "owner@example.org"));
    // a top-level domain never aligns
    assertFalse(MailAuth.aligned("example.org", "org"));
  }

  @Test
  void onlyCloudflareResultsCount() {
    assertEquals(MailAuth.Verdict.NOT_CLOUDFLARE, MailAuth.check(PASS.replace("mx.cloudflare.net;", "mx.evil.example;"),
        "owner@example.org"));
    assertEquals(MailAuth.Verdict.NO_RESULTS, MailAuth.check("", "owner@example.org"));
    assertEquals(MailAuth.Verdict.NO_RESULTS, MailAuth.check(null, "owner@example.org"));
  }

  @Test
  void commentsAndFoldingDoNotFoolTheParser() {
    String folded = "mx.cloudflare.net;\r\n dkim=pass (signature (nested) ok) header.d=example.org;\r\n\t"
        + "dmarc=pass header.from=example.org (dmarc=fail header.from=x)";
    assertEquals(MailAuth.Verdict.PASS, MailAuth.check(folded, "owner@example.org"));
    // a "dmarc=pass" hidden in a comment is not a result
    assertEquals(MailAuth.Verdict.DMARC_NOT_PASS, MailAuth.check(
        "mx.cloudflare.net; dkim=pass header.d=example.org (dmarc=pass header.from=example.org)", "owner@example.org"));
  }
}
