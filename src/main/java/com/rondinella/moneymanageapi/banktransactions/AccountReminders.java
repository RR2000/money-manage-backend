package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.imports.ImportLog;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The reminder to import a new statement: an account fed by files (rows from files, no bank linked, not a derived
 * savings account) is due when it has not been brought up to date for more than its days. Up to date: the later of
 * its newest movement from a file and its latest import (a statement with nothing new still counts; a movement typed
 * by hand does not). Each account can have it on or off and its own days; without a choice it is on, after
 * {@link #DEFAULT_DAYS} days, for an account brought up to date in the last {@link #ACTIVE_DAYS} days (one silent for
 * longer is likely closed, and would only nag). The import kind to offer is the one of the latest import into the
 * account, when the import history has one. Light: counts and days by source, no balances.
 */
@Service
public class AccountReminders {

  public static final int DEFAULT_DAYS = 30;
  public static final int ACTIVE_DAYS = 365;
  public static final int MAX_DAYS = 365;

  /**
   * One account: on or off, after how many days, {@code automatic}: no choice made (the default); {@code lastDate}: its
   * newest movement from a file, {@code lastImport}: the day of its latest import (null: none in the history),
   * {@code since}: the later of the two and {@code daysSince} how many days ago; {@code due}: on and older than its
   * days; {@code kind}: the import kind of its latest import.
   */
  public record Reminder(String accountId, String account, boolean enabled, int days, boolean automatic,
                         LocalDate lastDate, LocalDate lastImport, LocalDate since, Long daysSince, boolean due,
                         String kind) {
  }

  /**
   * A choice: {@code enabled} on or off (required); {@code days} 1 to {@link #MAX_DAYS}, null: the days it has (or the
   * default). Only the fields given change.
   */
  public record Choice(Boolean enabled, Integer days) {
  }

  /** what the reminder needs of an account: whether it is fed by files and its newest movement from a file */
  record Fed(String name, LocalDate lastFile) {
  }

  private final BankTransactionRepository transactions;
  private final MoneyAccounts accounts;
  private final AccountPages pages;
  private final AccountReminderRepository choices;
  private final ImportLog importLog;

  public AccountReminders(BankTransactionRepository transactions, MoneyAccounts accounts, AccountPages pages,
                          AccountReminderRepository choices, ImportLog importLog) {
    this.transactions = transactions;
    this.accounts = accounts;
    this.pages = pages;
    this.choices = choices;
    this.importLog = importLog;
  }

  /** every account fed by files, by name */
  public List<Reminder> list(LocalDate today) {
    Map<String, AccountReminder> chosen = choices.findAll().stream()
        .collect(Collectors.toMap(AccountReminder::getAccount, Function.identity()));
    Map<String, ImportLog.Latest> latest = importLog.latestByAccount();
    List<Reminder> out = new ArrayList<>();
    for (Fed f : fed().values()) {
      out.add(of(f, chosen.get(f.name()), latest.get(f.name()), today));
    }
    out.sort(Comparator.comparing(Reminder::account));
    return out;
  }

  /** the user's choice for one account ({@code id}: the id of its page); 409 for an account not fed by files */
  public Reminder choose(String id, Choice choice, LocalDate today) {
    String name = pages.nameOf(id);
    if (choice == null || choice.enabled() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ENABLED_MISSING");
    }
    if (choice.days() != null && (choice.days() < 1 || choice.days() > MAX_DAYS)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DAYS_OUT_OF_RANGE");
    }
    Fed account = fed().get(name);
    if (account == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "NO_REMINDER");
    }
    AccountReminder r = choices.findById(name).orElseGet(() -> {
      AccountReminder fresh = new AccountReminder();
      fresh.setAccount(name);
      fresh.setDays(DEFAULT_DAYS);
      return fresh;
    });
    if (choice.days() != null) {
      r.setDays(choice.days());
    }
    r.setEnabled(choice.enabled());
    choices.save(r);
    return of(account, r, importLog.latestByAccount().get(name), today);
  }

  /** the accounts fed by files, by name: rows from files, no bank linked, not derived */
  private Map<String, Fed> fed() {
    Set<String> linked = accounts.linked();
    Set<String> derived = accounts.derived();
    Map<String, Fed> out = new HashMap<>();
    for (Object[] row : transactions.countByAccountAndSource()) {
      String name = (String) row[0];
      if (row[1] == BankTransaction.Source.FILE && !linked.contains(name) && !derived.contains(name)) {
        Timestamp last = (Timestamp) row[4];
        out.put(name, new Fed(name, last == null ? null : last.toLocalDateTime().toLocalDate()));
      }
    }
    return out;
  }

  static Reminder of(Fed f, AccountReminder chosen, ImportLog.Latest latest, LocalDate today) {
    LocalDate lastImport = latest == null ? null : latest.at().atZone(AccountPages.ZONE).toLocalDate();
    LocalDate since = later(f.lastFile(), lastImport);
    Long daysSince = since == null ? null : ChronoUnit.DAYS.between(since, today);
    int days = chosen == null ? DEFAULT_DAYS : chosen.getDays();
    boolean enabled = chosen != null ? chosen.isEnabled() : daysSince != null && daysSince <= ACTIVE_DAYS;
    boolean due = enabled && daysSince != null && daysSince > days;
    return new Reminder(AccountPages.idOf(f.name()), f.name(), enabled, days, chosen == null, f.lastFile(), lastImport,
        since, daysSince, due, latest == null ? null : latest.kind());
  }

  private static LocalDate later(LocalDate a, LocalDate b) {
    return a == null ? b : b == null || a.isAfter(b) ? a : b;
  }
}
