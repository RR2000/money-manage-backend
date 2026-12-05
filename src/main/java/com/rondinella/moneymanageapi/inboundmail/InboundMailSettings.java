package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.tenant.TenantContext;

import java.util.List;
import java.util.Locale;

/**
 * Import by e-mail, from the environment. Off (every endpoint 404) unless the shared secret of the mail Worker (at
 * least 32 characters), the user who receives the files and the import address are set.
 *
 * @param secret         the HMAC key the Worker signs every request with (Worker secret and OpenBao, never in a file)
 * @param userId         the one user the files of {@code address} go to (public.users.id)
 * @param address        the import address the Worker says the mail was sent to (money@... on prod, money-dev@...)
 * @param defaultSenders the authorised senders the user starts with, until changed in the settings
 */
public record InboundMailSettings(String secret, Long userId, String address, List<String> defaultSenders) {

  public static final int MIN_SECRET = 32;

  public boolean enabled() {
    return secret != null && secret.length() >= MIN_SECRET && userId != null && address != null
        && address.contains("@");
  }

  /** the feature is there for the user of this schema */
  public boolean enabledFor(String schema) {
    return enabled() && TenantContext.schemaOf(userId).equals(schema);
  }

  public String schema() {
    return TenantContext.schemaOf(userId);
  }

  public boolean isAddress(String recipient) {
    return recipient != null && address != null && address.equalsIgnoreCase(recipient.strip());
  }

  static String lower(String s) {
    return s == null ? "" : s.strip().toLowerCase(Locale.ROOT);
  }

  @Override
  public String toString() {
    return "InboundMailSettings[enabled=" + enabled() + "]";
  }
}
