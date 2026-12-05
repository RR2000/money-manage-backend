package com.rondinella.moneymanageapi.imports;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.savings.DerivedAccount;
import com.rondinella.moneymanageapi.savings.DerivedAccountRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What each file of an upload is, by its content: every {@link ImportDetector} looks at it, the strongest match is the
 * kind, and for the kinds that go into an account, the account it goes into. Read only: nothing is written, no
 * account is made.
 * <ul>
 *   <li>no detector takes the file: {@code kind} null, reason UNKNOWN;</li>
 *   <li>two kinds as strong as each other: the first in menu order, the other in {@code others}, reason
 *   SEVERAL_KINDS;</li>
 *   <li>several accounts could take it: the best preselected, reason SEVERAL_ACCOUNTS;</li>
 *   <li>no account fits: a new name proposed ({@code suggestedNew}), reason NO_ACCOUNT (the file itself is sure).</li>
 * </ul>
 * {@code sure} is false for an unknown or ambiguous file, for several accounts, and for a weak match (e.g. a prices CSV,
 * whose ISIN the user always picks).
 */
@Service
public class ImportDetection {

  public static final int MAX_FILES = 60;
  public static final long MAX_BYTES = 20L * 1024 * 1024;

  public enum Reason { UNKNOWN, SEVERAL_KINDS, SEVERAL_ACCOUNTS, NO_ACCOUNT }

  public record FileResult(String file, ImportKind kind, boolean sure, List<ImportKind> others, AccountGuess account,
                           Reason reason) {
  }

  public record Result(List<FileResult> files) {
  }

  private final Map<ImportKind, ImportDetector> detectors = new EnumMap<>(ImportKind.class);
  private final BankTransactionRepository transactions;
  private final DerivedAccountRepository derived;

  public ImportDetection(List<ImportDetector> detectors, BankTransactionRepository transactions,
                         DerivedAccountRepository derived) {
    for (ImportDetector d : detectors) {
      if (this.detectors.put(d.kind(), d) != null) {
        throw new IllegalStateException("two detectors for " + d.kind());
      }
    }
    this.transactions = transactions;
    this.derived = derived;
  }

  public List<ImportKind.View> kinds() {
    return java.util.Arrays.stream(ImportKind.values()).map(ImportKind::view).toList();
  }

  /**
   * No transaction around it: only the accounts are read from the database, then the files are parsed without holding
   * a connection.
   */
  public Result detect(List<MultipartFile> files) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES", Map.of("max", MAX_FILES));
    }
    if (files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_BYTES) {
      throw new ApiError(HttpStatus.CONTENT_TOO_LARGE, "FILES_TOO_LARGE", "FILES_TOO_LARGE",
          Map.of("maxMb", MAX_BYTES / 1024 / 1024));
    }
    Accounts accounts = accounts();
    List<FileResult> out = new ArrayList<>();
    for (MultipartFile f : files) {
      byte[] bytes;
      try {
        bytes = f.getBytes();
      } catch (IOException e) {
        bytes = new byte[0];
      }
      try (FileSample sample = new FileSample(f.getOriginalFilename(), bytes)) {
        out.add(detect(sample, accounts));
      }
    }
    return new Result(out);
  }

  /**
   * The accounts a file can go into. The derived ones (made from another account's rows) are never one, except for a
   * savings statement: it goes into its derived savings account and replaces the estimate (RevolutMergeImport).
   */
  record Accounts(List<String> own, List<String> withDerived) {

    List<String> forKind(ImportKind kind) {
      return kind == ImportKind.REVOLUT_SAVINGS ? withDerived : own;
    }
  }

  private Accounts accounts() {
    List<String> made = derived.findAll().stream().map(DerivedAccount::getName).filter(java.util.Objects::nonNull)
        .toList();
    Set<String> madeLower = made.stream().map(n -> n.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    List<String> own = transactions.findDistinctAccounts().stream().filter(a -> a != null && !madeLower.contains(
        a.toLowerCase(Locale.ROOT))).toList();
    List<String> withDerived = new ArrayList<>(own);
    made.stream().filter(n -> withDerived.stream().noneMatch(n::equalsIgnoreCase)).forEach(withDerived::add);
    return new Accounts(own, List.copyOf(withDerived));
  }

  /** one file against the accounts there (the same list for every kind) */
  public FileResult detect(FileSample sample, List<String> accounts) {
    return detect(sample, new Accounts(accounts, accounts));
  }

  private record Hit(ImportKind kind, int strength) {
  }

  /** one file against the accounts there */
  FileResult detect(FileSample sample, Accounts accounts) {
    List<Hit> hits = new ArrayList<>();
    detectors.forEach((kind, d) -> {
      int strength;
      try {
        strength = d.detect(sample);
      } catch (RuntimeException | StackOverflowError e) {
        strength = ImportDetector.NONE;
      }
      if (strength > ImportDetector.NONE) {
        hits.add(new Hit(kind, strength));
      }
    });
    if (hits.isEmpty()) {
      return new FileResult(sample.name(), null, false, List.of(), null, Reason.UNKNOWN);
    }
    hits.sort(Comparator.comparingInt((Hit h) -> -h.strength()).thenComparing(Hit::kind));
    Hit best = hits.getFirst();
    List<ImportKind> others = hits.stream().skip(1).map(Hit::kind).toList();
    boolean tie = hits.size() > 1 && hits.get(1).strength() == best.strength();
    boolean sure = !tie && best.strength() >= ImportDetector.SURE;
    Reason reason = tie ? Reason.SEVERAL_KINDS : null;
    AccountGuess account = null;
    if (best.kind().needsAccount()) {
      try {
        account = detectors.get(best.kind()).account(sample, accounts.forKind(best.kind()));
      } catch (RuntimeException | StackOverflowError e) {
        account = null;
      }
    }
    if (account != null && !account.fixed()) {
      if (account.candidates().size() > 1 && !account.named()) {
        sure = false;
        reason = reason == null ? Reason.SEVERAL_ACCOUNTS : reason;
      } else if (account.name() == null) {
        reason = reason == null ? Reason.NO_ACCOUNT : reason;
      }
    }
    return new FileResult(sample.name(), best.kind(), sure, others, account, reason);
  }
}
