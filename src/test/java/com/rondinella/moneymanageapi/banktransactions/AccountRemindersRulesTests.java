package com.rondinella.moneymanageapi.banktransactions;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Which accounts have the reminder and when it is due. Made-up accounts. */
class AccountRemindersRulesTests {

  private static final LocalDate TODAY = LocalDate.of(2030, 6, 30);

  private static MoneyAccounts.Summary account(long fileRows, long manualRows, long bankRows, boolean linked,
                                               boolean derived, LocalDate last) {
    return new MoneyAccounts.Summary("Conto", fileRows + manualRows + bankRows, fileRows, manualRows, bankRows,
        last == null ? null : last.minusYears(1), last, linked, "abc", BigDecimal.TEN, "EUR", derived, null);
  }

  private static AccountReminder chosen(boolean enabled, int days) {
    AccountReminder r = new AccountReminder();
    r.setAccount("Conto");
    r.setEnabled(enabled);
    r.setDays(days);
    return r;
  }

  @Test
  void onlyAnAccountFedByFilesAloneHasIt() {
    LocalDate last = TODAY.minusDays(40);
    assertTrue(AccountReminders.fedByFiles(account(10, 2, 0, false, false, last)));
    assertFalse(AccountReminders.fedByFiles(account(0, 5, 0, false, false, last)), "manual only");
    assertFalse(AccountReminders.fedByFiles(account(10, 0, 5, true, false, last)), "a bank is linked");
    assertFalse(AccountReminders.fedByFiles(account(10, 0, 0, false, true, last)), "derived savings");
  }

  @Test
  void dueAfterItsDaysOnByDefaultOnlyForAnAccountActiveInTheLastYear() {
    AccountReminders.Reminder thirty = AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(30)), null,
        "REVOLUT", TODAY);
    assertTrue(thirty.enabled());
    assertFalse(thirty.due(), "30 days is not older than 30");
    assertTrue(AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(31)), null, null, TODAY).due());
    AccountReminders.Reminder year = AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(365)), null,
        null, TODAY);
    assertTrue(year.enabled() && year.due());
    AccountReminders.Reminder silent = AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(366)), null,
        null, TODAY);
    assertFalse(silent.enabled() || silent.due());
    assertTrue(silent.automatic());

    AccountReminders.Reminder mine = AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(366)),
        chosen(true, 365), null, TODAY);
    assertTrue(mine.enabled() && mine.due());
    assertFalse(mine.automatic());
    assertFalse(AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(90)), chosen(false, 30), null,
        TODAY).due(), "switched off");
    assertFalse(AccountReminders.of(account(1, 0, 0, false, false, TODAY.minusDays(90)), chosen(true, 90), null,
        TODAY).due());
  }
}
