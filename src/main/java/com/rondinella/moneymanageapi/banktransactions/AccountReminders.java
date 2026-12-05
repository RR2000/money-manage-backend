package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.imports.ImportLog;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The reminder to import a new statement: an account fed only by files (no bank linked, not a derived savings account)
 * whose newest movement is older than its days is due. Each account can have it on or off and its own days; without a
 * choice it is on, after {@link #DEFAULT_DAYS} days, for an account with movements in the last {@link #ACTIVE_DAYS}
 * days (an account silent for longer is likely closed, and would only nag). The import kind to offer is the one of the
 * latest import into the account, when the import history has one.
 */
@Service
public class AccountReminders {

  public static final int DEFAULT_DAYS = 30;
  public static final int ACTIVE_DAYS = 365;
  public static final int MAX_DAYS = 365;

  /**
   * One account: on or off, after how many days, {@code automatic}: no choice made (the default); its newest day and
   * how many days ago; {@code due}: on and older than its days; {@code kind}: the import kind of its latest import.
   */
  public record Reminder(String accountId, String account, boolean enabled, int days, boolean automatic,
                         LocalDate lastDate, Long daysSince, boolean due, String kind) {
  }

  /** a choice: on or off, and after how many days (null: the days it has) */
  public record Choice(Boolean enabled, Integer days) {
  }

  private final MoneyAccounts accounts;
  private final AccountPages pages;
  private final AccountReminderRepository choices;
  private final ImportLog importLog;

  public AccountReminders(MoneyAccounts accounts, AccountPages pages, AccountReminderRepository choices,
                          ImportLog importLog) {
    this.accounts = accounts;
    this.pages = pages;
    this.choices = choices;
    this.importLog = importLog;
  }

  /** every account fed only by files, by name */
  public List<Reminder> list(LocalDate today) {
    Map<String, AccountReminder> chosen = choices.findAll().stream()
        .collect(Collectors.toMap(AccountReminder::getAccount, Function.identity()));
    Map<String, String> kinds = importLog.latestKindByAccount();
    List<Reminder> out = new ArrayList<>();
    for (MoneyAccounts.Summary s : accounts.list()) {
      if (fedByFiles(s)) {
        out.add(of(s, chosen.get(s.name()), kinds.get(s.name()), today));
      }
    }
    out.sort(Comparator.comparing(Reminder::account));
    return out;
  }

  /** the user's choice for one account ({@code id}: the id of its page) */
  public Reminder choose(String id, Choice choice, LocalDate today) {
    String name = pages.nameOf(id);
    if (choice == null || choice.enabled() == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ENABLED_MISSING");
    }
    MoneyAccounts.Summary account = accounts.list().stream().filter(s -> s.name().equals(name)).findFirst()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND"));
    if (!fedByFiles(account)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "NO_REMINDER");
    }
    AccountReminder r = choices.findById(name).orElseGet(() -> {
      AccountReminder fresh = new AccountReminder();
      fresh.setAccount(name);
      fresh.setDays(DEFAULT_DAYS);
      return fresh;
    });
    if (choice.days() != null) {
      if (choice.days() < 1 || choice.days() > MAX_DAYS) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "DAYS_OUT_OF_RANGE");
      }
      r.setDays(choice.days());
    }
    r.setEnabled(choice.enabled());
    choices.save(r);
    return of(account, r, importLog.latestKindByAccount().get(name), today);
  }

  static boolean fedByFiles(MoneyAccounts.Summary s) {
    return s.fileRows() > 0 && !s.linked() && !s.derived();
  }

  static Reminder of(MoneyAccounts.Summary s, AccountReminder chosen, String kind, LocalDate today) {
    LocalDate last = s.lastDate();
    Long since = last == null ? null : ChronoUnit.DAYS.between(last, today);
    int days = chosen == null ? DEFAULT_DAYS : chosen.getDays();
    boolean enabled = chosen != null ? chosen.isEnabled() : since != null && since <= ACTIVE_DAYS;
    boolean due = enabled && since != null && since > days;
    return new Reminder(s.id(), s.name(), enabled, days, chosen == null, last, since, due, kind);
  }
}
