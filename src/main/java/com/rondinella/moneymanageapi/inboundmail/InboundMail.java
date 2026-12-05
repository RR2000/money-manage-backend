package com.rondinella.moneymanageapi.inboundmail;

import com.rondinella.moneymanageapi.auth.mail.MailSettings;
import com.rondinella.moneymanageapi.auth.mail.Mailer;
import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.ImportDetection;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * A mail with files for money, as the Worker "money-mail" (ferraglia, cloudflare/money-mail) sends it.
 * <ol>
 *   <li>The request: signed by the Worker (HMAC over sender, authentication results and body hash), at most 5 minutes
 *   old, never seen before (MailSignature); otherwise 401/409 and nothing else.</li>
 *   <li>The sender: the mail went to the import address, Cloudflare's DMARC is {@code pass} and From is aligned
 *   (MailAuth, the same check as the Worker), and From is one of the authorised senders of the user. Otherwise the
 *   mail is dropped without a reply (202, only a line in the log: never an address of somebody else, never a file).</li>
 *   <li>The files (only PDF, CSV and XLSX, the limits of the Worker again) are kept in the user's schema, PENDING, for
 *   7 days. Nothing is written to the accounts.</li>
 *   <li>Then, after the answer: every file through {@code /detect} and the dry run of its kind; no recognisable
 *   file: the mail is deleted. A reply to the sender says what arrived, in the user's language.</li>
 * </ol>
 * The user confirms each file on /import, which imports it with the endpoint of its kind (like an upload) and then
 * tells {@link MailImports} it is done: only then the bytes are deleted. Logs carry counts and codes, never names,
 * addresses of senders or anything inside a file.
 */
@Service
public class InboundMail {

  private static final Logger log = LoggerFactory.getLogger(InboundMail.class);

  public static final Duration KEEP = Duration.ofDays(7);

  /** the answer to the Worker: the HTTP status and a code (never more) */
  public record Answer(HttpStatus status, String result) {
  }

  /** NEW: something new to import; THERE: nothing new; LOOK: to look at on the page */
  public enum Outcome { NEW, THERE, LOOK }

  private final InboundMailSettings settings;
  private final MailSignature signature;
  private final MailImportStore store;
  private final MailImports imports;
  private final ImportDetection detection;
  private final MailDryRun dryRun;
  private final MailSettings mailSettings;
  private final Mailer mailer;
  private final ExecutorService executor;
  private final Clock clock;
  private final TransactionTemplate transactions;

  @Autowired
  public InboundMail(InboundMailSettings settings, MailImportStore store, MailImports imports,
                     ImportDetection detection, MailDryRun dryRun, MailSettings mailSettings, Mailer mailer,
                     @Qualifier("inboundMailExecutor") ExecutorService executor,
                     PlatformTransactionManager transactionManager) {
    this(settings, store, imports, detection, dryRun, mailSettings, mailer, executor, transactionManager,
        Clock.systemUTC());
  }

  InboundMail(InboundMailSettings settings, MailImportStore store, MailImports imports, ImportDetection detection,
              MailDryRun dryRun, MailSettings mailSettings, Mailer mailer, ExecutorService executor,
              PlatformTransactionManager transactionManager, Clock clock) {
    this.transactions = new TransactionTemplate(transactionManager);
    this.settings = settings;
    this.signature = new MailSignature(settings.secret() == null ? "" : settings.secret());
    this.store = store;
    this.imports = imports;
    this.detection = detection;
    this.dryRun = dryRun;
    this.mailSettings = mailSettings;
    this.mailer = mailer;
    this.executor = executor;
    this.clock = clock;
  }

  public Answer receive(byte[] body, String timestamp, String sig) {
    if (!settings.enabled()) {
      return new Answer(HttpStatus.NOT_FOUND, "OFF");
    }
    InboundMessage m;
    try {
      m = InboundMessage.parse(body);
    } catch (InboundMessage.BadMessage e) {
      log.warn("Import by e-mail: request refused, not a mail of the Worker ({})", e.getMessage());
      return new Answer(HttpStatus.BAD_REQUEST, "BAD_REQUEST");
    }
    Instant now = clock.instant();
    MailSignature.Verdict v = signature.verify(timestamp, sig, m, now);
    if (v == MailSignature.Verdict.REPLAY) {
      log.warn("Import by e-mail: request refused, replayed");
      return new Answer(HttpStatus.CONFLICT, "REPLAY");
    }
    if (v != MailSignature.Verdict.OK) {
      log.warn("Import by e-mail: request refused, signature {}", v);
      return new Answer(HttpStatus.UNAUTHORIZED, "SIGNATURE");
    }
    if (!settings.isAddress(m.recipient())) {
      log.info("Import by e-mail: dropped, not the import address of this server");
      return new Answer(HttpStatus.ACCEPTED, "DROPPED");
    }
    MailAuth.Verdict auth = MailAuth.check(m.authResults(), m.from());
    if (auth != MailAuth.Verdict.PASS) {
      log.info("Import by e-mail: dropped, sender not authenticated ({})", auth);
      return new Answer(HttpStatus.ACCEPTED, "DROPPED");
    }
    String schema = settings.schema();
    MailImportStore.Settings s = imports.settingsOf(schema);
    if (!s.senders().contains(m.from())) {
      log.info("Import by e-mail: dropped, sender not authorised ({} files)", m.attachments().size());
      return new Answer(HttpStatus.ACCEPTED, "DROPPED");
    }
    List<String> skipped = new ArrayList<>();
    m.skipped().forEach(k -> skipped.add(k.name() + ": " + skipReason(k.reason(), s.language())));
    List<InboundMessage.Attachment> taken = new ArrayList<>();
    for (InboundMessage.Attachment a : m.attachments()) {
      if (InboundMessage.allowed(a.name(), a.bytes())) {
        taken.add(a);
      } else {
        skipped.add(a.name() + ": " + skipReason("TYPE", s.language()));
      }
    }
    if (taken.isEmpty()) {
      log.info("Import by e-mail: authorised sender, no attachment to take ({} skipped)", skipped.size());
      MailTexts.Text text = MailTexts.nothing(s.language(), m.subject(), List.of(), skipped, web());
      try {
        executor.execute(() -> reply(m.from(), text));
      } catch (RejectedExecutionException e) {
        log.warn("Import by e-mail: reply dropped, queue full");
      }
      return new Answer(HttpStatus.ACCEPTED, "NOTHING");
    }
    // the mail and its files together, or nothing
    Optional<Long> id = transactions.execute(status -> {
      Optional<Long> made = store.insertMail(schema, now, now.plus(KEEP), m.from(), m.subject(), m.bodySha256(),
          skipped);
      made.ifPresent(mailId -> {
        for (int i = 0; i < taken.size(); i++) {
          InboundMessage.Attachment a = taken.get(i);
          store.insertFile(schema, mailId, i, a.name(), a.contentType(), a.bytes(), a.sha256());
        }
      });
      return made;
    });
    if (id == null || id.isEmpty()) {
      log.info("Import by e-mail: the same mail again, kept once");
      return new Answer(HttpStatus.ACCEPTED, "DUPLICATE");
    }
    log.info("Import by e-mail: mail {} received, {} files kept, {} skipped", id.get(), taken.size(), skipped.size());
    queue(schema, id.get(), m.from(), m.subject());
    return new Answer(HttpStatus.ACCEPTED, "ACCEPTED");
  }

  private void queue(String schema, long mailId, String sender, String subject) {
    try {
      executor.execute(() -> check(schema, mailId, sender, subject));
    } catch (RejectedExecutionException e) {
      log.warn("Import by e-mail: check queue full, mail {} left unchecked, its files wait on the page all the same",
          mailId);
      unchecked(schema, mailId);
    }
  }

  /**
   * After a restart: the mails still RECEIVED (their check was queued or running when the server stopped) are checked
   * again, so that none stays "checking" on the page until it expires.
   */
  @EventListener(ApplicationReadyEvent.class)
  public void checkLeftovers() {
    if (!settings.enabled()) {
      return;
    }
    try {
      String schema = settings.schema();
      for (MailImportStore.Mail mail : store.pendingMails(schema, 100)) {
        if ("RECEIVED".equals(mail.state())) {
          queue(schema, mail.id(), mail.sender(), mail.subject());
        }
      }
    } catch (RuntimeException e) {
      log.warn("Import by e-mail: mails left unchecked not looked for ({})", e.getClass().getSimpleName());
    }
  }

  /**
   * A mail whose check could not run or failed: its files not checked yet are to look at by hand, and the mail is
   * done checking (the page stops waiting). No reply: the files wait on the page all the same.
   */
  private void unchecked(String schema, long mailId) {
    try {
      for (MailImportStore.FileRow r : store.files(schema, mailId)) {
        if (r.outcome() == null) {
          store.check(schema, r.id(), new MailImportStore.Check(null, false, null, null, null, null,
              Outcome.LOOK.name(), "CHECK_FAILED"));
        }
      }
      store.setState(schema, mailId, "CHECKED");
    } catch (RuntimeException e) {
      log.warn("Import by e-mail: mail {} could not be marked unchecked ({})", mailId, e.getClass().getSimpleName());
    }
  }

  /** every file of the mail detected and dry run, the result kept on its row, then the reply */
  void check(String schema, long mailId, String sender, String subject) {
    try {
      TenantContext.runAs(schema, () -> {
        checkNow(schema, mailId, sender, subject);
        return null;
      });
    } catch (RuntimeException e) {
      log.warn("Import by e-mail: check of mail {} failed ({}): its files wait on the page all the same", mailId,
          e.getClass().getSimpleName());
      unchecked(schema, mailId);
    }
  }

  private void checkNow(String schema, long mailId, String sender, String subject) {
    MailImportStore.Mail mail = store.mail(schema, mailId).orElse(null);
    if (mail == null) {
      return;
    }
    MailImportStore.Settings s = imports.settingsOf(schema);
    List<MailImportStore.FileRow> rows = store.files(schema, mailId);
    List<MultipartFile> files = new ArrayList<>();
    for (MailImportStore.FileRow r : rows) {
      files.add(new BytesFile(r.name(), r.contentType(), store.bytes(schema, mailId, r.id()).orElse(new byte[0])));
    }
    List<ImportDetection.FileResult> found = detection.detect(files).files();
    if (found.stream().allMatch(f -> f.kind() == null)) {
      store.deleteMail(schema, mailId);
      log.info("Import by e-mail: mail {} had no file money can import, deleted", mailId);
      reply(sender, MailTexts.nothing(s.language(), subject, rows.stream().map(MailImportStore.FileRow::name).toList(),
          mail.skipped(), web()));
      return;
    }
    // the files one request takes together (as the page groups them): the same family and the same account
    Map<String, List<Integer>> groups = new LinkedHashMap<>();
    for (int i = 0; i < found.size(); i++) {
      ImportDetection.FileResult f = found.get(i);
      String key = f.kind() == null ? "unknown:" + i : family(f.kind(), i) + "|" + accountKey(f);
      groups.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
    }
    List<MailTexts.Line> lines = new ArrayList<>();
    int fresh = 0;
    int look = 0;
    for (List<Integer> group : groups.values()) {
      ImportDetection.FileResult first = found.get(group.getFirst());
      List<String> names = group.stream().map(i -> rows.get(i).name()).toList();
      if (first.kind() == null) {
        store.check(schema, rows.get(group.getFirst()).id(), new MailImportStore.Check(null, false, null, null, null,
            null, Outcome.LOOK.name(), "UNKNOWN"));
        lines.add(new MailTexts.Line(names, null, null, false, null, null, null, Outcome.LOOK.name(), "UNKNOWN"));
        look++;
        continue;
      }
      Target target = target(first);
      MailDryRun.Outlook o = dryRun.run(first.kind(), group.stream().map(files::get).toList(), target.account(),
          target.newAccount());
      boolean sure = group.stream().allMatch(i -> found.get(i).sure());
      String note = o.note() != null ? o.note() : !sure ? noteOf(group.stream().map(found::get).toList()) : null;
      Outcome outcome = note != null || o.look() > 0 ? Outcome.LOOK : o.fresh() > 0 ? Outcome.NEW : Outcome.THERE;
      String account = target.account() != null ? target.account() : target.newAccount();
      for (int k = 0; k < group.size(); k++) {
        int i = group.get(k);
        // the counts of a group on its first file: a request counts them once
        store.check(schema, rows.get(i).id(), new MailImportStore.Check(found.get(i).kind().name(), found.get(i).sure(),
            account, k == 0 ? o.fresh() : null, k == 0 ? o.there() : null, k == 0 ? o.look() : null, outcome.name(),
            note));
      }
      lines.add(new MailTexts.Line(names, first.kind(), account, target.account() == null && account != null,
          o.fresh(), o.there(), o.look(), outcome.name(), note));
      fresh += o.fresh();
      look += outcome == Outcome.LOOK ? 1 : 0;
    }
    store.setState(schema, mailId, "CHECKED");
    log.info("Import by e-mail: mail {} checked, {} files in {} lines, {} new rows, {} lines to look at", mailId,
        rows.size(), lines.size(), fresh, look);
    reply(sender, MailTexts.received(s.language(), subject, mail.expiresAt(), lines, mail.skipped(), web()));
  }

  private record Target(String account, String newAccount) {
  }

  /** the account the page preselects: the one there, else the new name proposed; none for a fixed account */
  private static Target target(ImportDetection.FileResult f) {
    AccountGuess a = f.account();
    if (a == null || !f.kind().needsAccount()) {
      return new Target(null, null);
    }
    if (a.fixed()) {
      return new Target(null, null);
    }
    if (a.name() != null) {
      return new Target(a.name(), null);
    }
    return new Target(null, a.suggestedNew() != null ? a.suggestedNew() : defaultName(f.kind()));
  }

  private static String defaultName(ImportKind kind) {
    return switch (kind) {
      case REVOLUT_SAVINGS -> "Revolut Savings";
      case INTESA_PDF -> "Intesa";
      case HYPE_YEARLY, HYPE_LIST -> "Hype";
      default -> "Revolut";
    };
  }

  private static String family(ImportKind kind, int i) {
    return switch (kind) {
      case INTESA_PDF -> "INTESA";
      case HYPE_YEARLY, HYPE_LIST -> "HYPE";
      case PAYSLIP, TAX_CERTIFICATE -> "SALARY";
      default -> kind.name() + ":" + i;
    };
  }

  private static String accountKey(ImportDetection.FileResult f) {
    Target t = target(f);
    return t.account() != null ? t.account() : t.newAccount() != null ? "new:" + t.newAccount() : "";
  }

  private static String noteOf(List<ImportDetection.FileResult> files) {
    return files.stream().map(ImportDetection.FileResult::reason).filter(r -> r != null)
        .map(Enum::name).findFirst().orElse("NOT_SURE");
  }

  private static String skipReason(String reason, String language) {
    boolean it = !"en".equals(language);
    return switch (reason == null ? "" : reason) {
      case "SIZE" -> it ? "piu' di 10 MB" : "more than 10 MB";
      case "COUNT" -> it ? "oltre i 10 file" : "beyond 10 files";
      case "TOTAL" -> it ? "oltre i 20 MB in tutto" : "beyond 20 MB in all";
      default -> it ? "tipo non accettato" : "type not accepted";
    };
  }

  private String web() {
    String w = mailSettings.webUrl();
    if (w == null || w.isBlank()) {
      return "";
    }
    return w.endsWith("/") ? w.substring(0, w.length() - 1) : w;
  }

  /** the reply, only ever to an authorised sender; with mail off (develop) only a line in the log */
  private void reply(String to, MailTexts.Text text) {
    if (!mailSettings.enabled()) {
      log.info("Import by e-mail: reply not sent, mail is off");
      return;
    }
    try {
      mailer.send(to, text.subject(), text.body());
    } catch (RuntimeException e) {
      log.warn("Import by e-mail: reply not sent ({})", e.getClass().getSimpleName());
    }
  }
}
