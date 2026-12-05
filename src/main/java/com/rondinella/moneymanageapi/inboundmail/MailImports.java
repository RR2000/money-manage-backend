package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import com.rondinella.moneymanageapi.auth.mail.MailSettings;
import com.rondinella.moneymanageapi.auth.mail.Mailer;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

/**
 * The user's side of the import by e-mail (only for the user of {@code app.inbound-mail.user}, 404 for the others):
 * the mails whose files wait, the bytes of a file for the import page, a file imported or discarded (its bytes
 * deleted at once: name, size and SHA-256 stay), the settings (authorised senders, language of the replies, "done"
 * mail), and every hour the files past their 7 days deleted.
 */
@Service
public class MailImports {

  private static final Logger log = LoggerFactory.getLogger(MailImports.class);

  public static final int MAX_SENDERS = 20;
  private static final Pattern ADDRESS = Pattern.compile("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9-]+(\\.[a-z0-9-]+)+");

  /** a file of a mail as the page shows it (never its bytes) */
  public record FileView(long id, String name, long size, String sha256, String status, String kind, Boolean sure,
                         String account, Integer fresh, Integer there, Integer look, String outcome, String note) {
  }

  /** a mail with files still waiting; {@code checked} false while the check on arrival runs */
  public record MailView(long id, Instant receivedAt, Instant expiresAt, String sender, String subject, boolean checked,
                         List<String> skipped, List<FileView> files) {
  }

  /** the import address and the mails whose files wait */
  public record Pending(String address, List<MailView> mails) {
  }

  public record SettingsView(String address, List<String> senders, String language, boolean doneMail) {
  }

  public record SettingsUpdate(List<String> senders, String language, Boolean doneMail) {
  }

  /** what the page says after the write of a file: how many rows it added (null: not counted) */
  public record Imported(Integer added) {
  }

  private final InboundMailSettings settings;
  private final MailImportStore store;
  private final UserRepository users;
  private final MailSettings mailSettings;
  private final Mailer mailer;
  private final ExecutorService mailExecutor;
  private final Clock clock;

  @Autowired
  public MailImports(InboundMailSettings settings, MailImportStore store, UserRepository users,
                     MailSettings mailSettings, Mailer mailer, @Qualifier("mailExecutor") ExecutorService mailExecutor) {
    this(settings, store, users, mailSettings, mailer, mailExecutor, Clock.systemUTC());
  }

  MailImports(InboundMailSettings settings, MailImportStore store, UserRepository users, MailSettings mailSettings,
              Mailer mailer, ExecutorService mailExecutor, Clock clock) {
    this.settings = settings;
    this.store = store;
    this.users = users;
    this.mailSettings = mailSettings;
    this.mailer = mailer;
    this.mailExecutor = mailExecutor;
    this.clock = clock;
  }

  /** the schema of the logged-in user, when the feature is there for them; 404 otherwise */
  private String schema() {
    String schema = TenantContext.current();
    if (!settings.enabledFor(schema)) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    return schema;
  }

  /** the settings of {@code schema}; the first time, the senders of the environment, Italian, "done" mail on */
  MailImportStore.Settings settingsOf(String schema) {
    return store.settings(schema).orElseGet(() -> {
      MailImportStore.Settings first = new MailImportStore.Settings(settings.defaultSenders(), "it", true);
      store.saveSettings(schema, first);
      return first;
    });
  }

  public SettingsView settings() {
    MailImportStore.Settings s = settingsOf(schema());
    return new SettingsView(settings.address(), s.senders(), s.language(), s.doneMail());
  }

  public SettingsView update(SettingsUpdate u) {
    String schema = schema();
    MailImportStore.Settings now = settingsOf(schema);
    List<String> senders = now.senders();
    if (u.senders() != null) {
      senders = u.senders().stream().map(InboundMailSettings::lower).filter(s -> !s.isEmpty()).distinct().toList();
      // stored one per line in VARCHAR(2000) (V36)
      if (senders.size() > MAX_SENDERS || String.join("\n", senders).length() > 2000
          || senders.stream().anyMatch(s -> s.length() > 254 || !ADDRESS.matcher(s).matches())) {
        throw new ApiError(HttpStatus.BAD_REQUEST, "MAIL_SENDERS", "MAIL_SENDERS", Map.of("max", MAX_SENDERS));
      }
    }
    String language = now.language();
    if (u.language() != null) {
      language = u.language().strip().toLowerCase(Locale.ROOT);
      if (!language.equals("it") && !language.equals("en")) {
        throw new ApiError(HttpStatus.BAD_REQUEST, "MAIL_LANGUAGE", "MAIL_LANGUAGE");
      }
    }
    store.saveSettings(schema, new MailImportStore.Settings(senders, language,
        u.doneMail() == null ? now.doneMail() : u.doneMail()));
    return settings();
  }

  public Pending pending() {
    String schema = schema();
    return new Pending(settings.address(), store.pendingMails(schema, 50).stream().map(m -> new MailView(m.id(), m.receivedAt(), m.expiresAt(),
        m.sender(), m.subject(), !"RECEIVED".equals(m.state()), m.skipped(),
        store.files(schema, m.id()).stream().map(f -> new FileView(f.id(), f.name(), f.size(), f.sha256(), f.status(),
            f.kind(), f.sure(), f.account(), f.fresh(), f.there(), f.look(), f.outcome(), f.note())).toList())).toList());
  }

  /** the name and the bytes of a file still waiting; 404 once it is not */
  public Map.Entry<String, byte[]> file(long mailId, long fileId) {
    String schema = schema();
    byte[] bytes = store.bytes(schema, mailId, fileId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    String name = store.files(schema, mailId).stream().filter(f -> f.id() == fileId).findFirst()
        .map(MailImportStore.FileRow::name).orElse("file");
    return Map.entry(name, bytes);
  }

  /** the page imported the file (through the endpoint of its kind): its bytes go */
  public void imported(long mailId, long fileId, Imported body) {
    resolve(mailId, fileId, "IMPORTED", body == null ? null : body.added());
  }

  public void discard(long mailId, long fileId) {
    resolve(mailId, fileId, "DISCARDED", null);
  }

  /**
   * every file still waiting of the mail discarded; if some were imported before, the mail is done: the "done" mail,
   * as after the last file imported
   */
  public void discardAll(long mailId) {
    String schema = schema();
    store.mail(schema, mailId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    int n = store.discardAll(schema, mailId, clock.instant());
    log.info("Import by e-mail: mail {} discarded, {} files deleted", mailId, n);
    if (n > 0) {
      doneMail(schema, mailId);
    }
  }

  private void resolve(long mailId, long fileId, String status, Integer added) {
    String schema = schema();
    if (!store.resolve(schema, mailId, fileId, status, added == null || added < 0 ? null : added, clock.instant())) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    log.info("Import by e-mail: a file of mail {} {}, its bytes deleted", mailId, status.toLowerCase(Locale.ROOT));
    doneMail(schema, mailId);
  }

  /** every file of the mail resolved and at least one imported: the "done" mail, once, if wanted */
  private void doneMail(String schema, long mailId) {
    List<MailImportStore.FileRow> files = store.files(schema, mailId);
    if (files.stream().anyMatch(f -> "PENDING".equals(f.status()))
        || files.stream().noneMatch(f -> "IMPORTED".equals(f.status()))) {
      return;
    }
    MailImportStore.Settings s = settingsOf(schema);
    MailImportStore.Mail mail = store.mail(schema, mailId).orElse(null);
    if (!s.doneMail() || mail == null || !mailSettings.enabled() || !s.senders().contains(mail.sender())
        || !store.markDoneMail(schema, mailId, clock.instant())) {
      return;
    }
    MailTexts.Text text = MailTexts.done(s.language(), mail.receivedAt(), files.stream()
        .map(f -> new MailTexts.DoneLine(f.name(), f.status(), f.added())).toList(), mailSettings.web());
    try {
      mailExecutor.execute(() -> {
        try {
          mailer.send(mail.sender(), text.subject(), text.body());
        } catch (RuntimeException e) {
          log.warn("Import by e-mail: done mail not sent ({})", e.getClass().getSimpleName());
        }
      });
    } catch (RejectedExecutionException e) {
      log.warn("Import by e-mail: done mail not queued");
    }
  }

  /** every hour: the files of the mails older than 7 days deleted (bytes only: the rows stay as history) */
  @Scheduled(cron = "${app.inbound-mail.expiry-cron:0 7 * * * *}")
  public void expire() {
    Instant now = clock.instant();
    for (User u : users.findAll()) {
      if (u.isDemo()) {
        continue;
      }
      String schema = TenantContext.schemaOf(u.getId());
      try {
        int n = store.expire(schema, now);
        if (n > 0) {
          log.info("Import by e-mail: {} files expired, bytes deleted", n);
        }
      } catch (RuntimeException e) {
        log.warn("Import by e-mail: expiry of a schema failed ({})", e.getClass().getSimpleName());
      }
    }
  }
}
