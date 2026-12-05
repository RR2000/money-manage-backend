package com.rondinella.moneymanageapi.banking;

import java.time.Duration;

/**
 * The counts of one sync run (scheduled, "sync now", the first import after a consent, a bank account given its
 * money account), for the one INFO line the run ends with. Numbers only: never names, IBANs, uids, amounts or
 * descriptions, so the line can be read in any log.
 *
 * <p>Every bank account of the run ends in exactly one of imported, withoutUid, skipped or failed, so
 * {@code accounts = imported + withoutUid + skipped + failed}.
 */
final class SyncRun {

  /** What started the run. */
  enum Trigger {
    SCHEDULED, MANUAL, CONSENT, ACCOUNT;

    String label() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  private final Trigger trigger;
  private int users;
  private int links;
  private int accounts;
  private int imported;
  private int withoutUid;
  private int skipped;
  private int failed;
  private int newMovements;
  private int matched;
  private int ambiguous;

  SyncRun(Trigger trigger) {
    this.trigger = trigger;
  }

  void user() {
    users++;
  }

  void link() {
    links++;
  }

  /** A bank account the bank session gave, imported into its money account. */
  void imported(int newMovements, int matched, int ambiguous) {
    accounts++;
    imported++;
    this.newMovements += newMovements;
    this.matched += matched;
    this.ambiguous += ambiguous;
  }

  /** Bank accounts the session gave without a uid: they cannot be asked for movements or balances. */
  void withoutUid(int n) {
    accounts += n;
    withoutUid += n;
  }

  /** A bank account not imported, not because of an error: no money account, link ended or paused, run stopped. */
  void skipped() {
    accounts++;
    skipped++;
  }

  /** A bank account whose import failed. */
  void failed() {
    accounts++;
    failed++;
  }

  /** The one line of the run. */
  String line(Duration duration) {
    return "Open banking sync run: trigger=" + trigger.label()
        + (trigger == Trigger.SCHEDULED ? " users=" + users : "")
        + " links=" + links
        + " accounts=" + accounts
        + " imported=" + imported
        + " withoutUid=" + withoutUid
        + " skipped=" + skipped
        + " failed=" + failed
        + " newMovements=" + newMovements
        + " matched=" + matched
        + " ambiguous=" + ambiguous
        + " durationMs=" + Math.max(0, duration.toMillis());
  }
}
