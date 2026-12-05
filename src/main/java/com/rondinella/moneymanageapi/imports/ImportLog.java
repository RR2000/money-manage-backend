package com.rondinella.moneymanageapi.imports;

import com.rondinella.moneymanageapi.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * The history of the imports: every real write of a file import (bank upload, Revolut merge, Intesa and Hype
 * statements, Degiro transactions, crypto, salary, instrument prices) adds one entry; a dry run adds none. The entry
 * is written after the import's transaction commits, in a transaction of its own, so an import rolled back leaves no
 * entry and an entry that cannot be written never breaks or rolls back the import (a warning in the log, that is all).
 * The result of the import itself is never changed.
 */
@Slf4j
@Service
public class ImportLog {

  public static final int MAX_LIMIT = 100;

  /**
   * One import: {@code kind} ({@link ImportKind} name), how many files and their names (none for a CSV sent as the
   * body), the account written (null: none, or several), the rows {@code added}, {@code matched} (already there) and
   * {@code ambiguous} (left for a look by hand), null when the import does not count them; {@code ok}: everything sent
   * was imported.
   */
  public record Entry(long id, Instant at, String kind, int files, List<String> fileNames, String account,
                      Integer added, Integer matched, Integer ambiguous, boolean ok, String note) {
  }

  private final ImportLogRepository entries;
  private final TransactionTemplate own;

  public ImportLog(ImportLogRepository entries, PlatformTransactionManager transactions) {
    this.entries = entries;
    this.own = new TransactionTemplate(transactions);
    this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * One real write; {@code fileNames} null or empty: one file sent as the body. Inside a transaction the entry waits
   * for its commit; outside one it is written at once. Never throws.
   */
  public void record(String kind, List<String> fileNames, String account, Integer added, Integer matched,
                     Integer ambiguous, boolean ok, String note) {
    ImportLogEntry e;
    try {
      e = entry(kind, fileNames, account, added, matched, ambiguous, ok, note);
    } catch (RuntimeException ex) {
      log.warn("Import history: entry for {} not made: {}", kind, ex.toString());
      return;
    }
    String schema = TenantContext.current();
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          save(schema, e);
        }
      });
    } else {
      save(schema, e);
    }
  }

  private void save(String schema, ImportLogEntry e) {
    try {
      TenantContext.runAs(schema, () -> own.execute(status -> entries.save(e)));
    } catch (RuntimeException ex) {
      log.warn("Import history: entry for {} not written: {}", e.getKind(), ex.toString());
    }
  }

  static ImportLogEntry entry(String kind, List<String> fileNames, String account, Integer added, Integer matched,
                              Integer ambiguous, boolean ok, String note) {
    ImportLogEntry e = new ImportLogEntry();
    e.setAt(Instant.now());
    e.setKind(cut(kind, 40));
    List<String> names = fileNames == null ? List.of()
        : fileNames.stream().map(n -> n == null ? "" : n.replaceAll("\\p{Cntrl}+", " ").strip()).toList();
    e.setFiles(names.isEmpty() ? 1 : names.size());
    e.setFileNames(names.isEmpty() ? null : cut(String.join("\n", names), 4000));
    e.setAccount(cut(account, 200));
    e.setAdded(added);
    e.setMatched(matched);
    e.setAmbiguous(ambiguous);
    e.setOk(ok);
    e.setNote(cut(note, 500));
    return e;
  }

  /** the latest entries, newest first ({@code limit} 1 to {@link #MAX_LIMIT}) */
  @Transactional(readOnly = true)
  public List<Entry> recent(int limit) {
    int n = Math.clamp(limit, 1, MAX_LIMIT);
    return entries.findAllByOrderByAtDescIdDesc(PageRequest.of(0, n)).stream()
        .map(e -> new Entry(e.getId(), e.getAt(), e.getKind(), e.getFiles(),
            e.getFileNames() == null ? List.of() : Arrays.asList(e.getFileNames().split("\n")), e.getAccount(),
            e.getAdded(), e.getMatched(), e.getAmbiguous(), e.isOk(), e.getNote()))
        .toList();
  }

  /** the latest import into one account: its kind and when */
  public record Latest(String kind, Instant at) {
  }

  /** the latest import into each account (only the imports that wrote one account) */
  @Transactional(readOnly = true)
  public java.util.Map<String, Latest> latestByAccount() {
    java.util.Map<String, Latest> out = new java.util.HashMap<>();
    for (Object[] row : entries.latestByAccount()) {
      out.putIfAbsent((String) row[0], new Latest((String) row[1], (Instant) row[2]));
    }
    return out;
  }

  /** at most {@code max} characters, never half of a surrogate pair */
  static String cut(String s, int max) {
    if (s == null || s.length() <= max) {
      return s;
    }
    return s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
  }
}
