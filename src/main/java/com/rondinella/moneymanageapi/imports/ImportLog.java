package com.rondinella.moneymanageapi.imports;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * The history of the imports: every real write of a file import (bank upload, Revolut merge, Intesa and Hype
 * statements, Degiro transactions, crypto, salary, instrument prices) adds one entry, in the import's own transaction;
 * a dry run adds none. The result of the import itself is never changed.
 */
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

  public ImportLog(ImportLogRepository entries) {
    this.entries = entries;
  }

  /** one real write; {@code fileNames} null or empty: one file sent as the body */
  @Transactional
  public void record(String kind, List<String> fileNames, String account, Integer added, Integer matched,
                     Integer ambiguous, boolean ok, String note) {
    ImportLogEntry e = new ImportLogEntry();
    e.setAt(Instant.now());
    e.setKind(cut(kind, 40));
    List<String> names = fileNames == null ? List.of()
        : fileNames.stream().map(n -> n == null ? "" : n.replaceAll("[\\r\\n]+", " ").strip()).toList();
    e.setFiles(names.isEmpty() ? 1 : names.size());
    e.setFileNames(names.isEmpty() ? null : cut(String.join("\n", names), 4000));
    e.setAccount(cut(account, 200));
    e.setAdded(added);
    e.setMatched(matched);
    e.setAmbiguous(ambiguous);
    e.setOk(ok);
    e.setNote(cut(note, 500));
    entries.save(e);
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

  private static String cut(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
