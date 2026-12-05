package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.imports.ImportLog;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** When the reminder of an account is due. Made-up accounts. */
class AccountRemindersRulesTests {

  private static final LocalDate TODAY = LocalDate.of(2030, 6, 30);

  private static AccountReminders.Fed fed(int daysAgo) {
    return new AccountReminders.Fed("Conto", TODAY.minusDays(daysAgo));
  }

  private static ImportLog.Latest imported(int daysAgo) {
    return new ImportLog.Latest("REVOLUT", TODAY.minusDays(daysAgo).atTime(12, 0).atZone(AccountPages.ZONE).toInstant());
  }

  private static AccountReminder chosen(boolean enabled, int days) {
    AccountReminder r = new AccountReminder();
    r.setAccount("Conto");
    r.setEnabled(enabled);
    r.setDays(days);
    return r;
  }

  @Test
  void dueAfterItsDaysOnByDefaultOnlyForAnAccountActiveInTheLastYear() {
    AccountReminders.Reminder thirty = AccountReminders.of(fed(30), null, null, TODAY);
    assertTrue(thirty.enabled());
    assertFalse(thirty.due(), "30 days is not older than 30");
    assertNull(thirty.kind());
    assertTrue(AccountReminders.of(fed(31), null, null, TODAY).due());
    AccountReminders.Reminder year = AccountReminders.of(fed(365), null, null, TODAY);
    assertTrue(year.enabled() && year.due());
    AccountReminders.Reminder silent = AccountReminders.of(fed(366), null, null, TODAY);
    assertFalse(silent.enabled() || silent.due());
    assertTrue(silent.automatic());

    AccountReminders.Reminder mine = AccountReminders.of(fed(366), chosen(true, 365), null, TODAY);
    assertTrue(mine.enabled() && mine.due());
    assertFalse(mine.automatic());
    assertFalse(AccountReminders.of(fed(90), chosen(false, 30), null, TODAY).due(), "switched off");
    assertFalse(AccountReminders.of(fed(90), chosen(true, 90), null, TODAY).due());
  }

  @Test
  void theLatestImportCountsEvenWithNothingNewAndTheLaterDayWins() {
    AccountReminders.Reminder r = AccountReminders.of(fed(80), null, imported(10), TODAY);
    assertEquals(TODAY.minusDays(10), r.since());
    assertEquals(TODAY.minusDays(80), r.lastDate());
    assertEquals(10L, r.daysSince());
    assertFalse(r.due());
    assertEquals("REVOLUT", r.kind());
    // an import older than the newest movement: the movement's day
    AccountReminders.Reminder older = AccountReminders.of(fed(40), null, imported(50), TODAY);
    assertEquals(TODAY.minusDays(40), older.since());
    assertTrue(older.due());
    // no movement from a file and no import: never due
    AccountReminders.Reminder none = AccountReminders.of(new AccountReminders.Fed("Conto", null), chosen(true, 1), null, TODAY);
    assertNull(none.since());
    assertFalse(none.due());
  }
}
