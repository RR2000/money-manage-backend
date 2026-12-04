package com.rondinella.moneymanageapi.imports;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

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

  public ImportDetection(List<ImportDetector> detectors, BankTransactionRepository transactions) {
    for (ImportDetector d : detectors) {
      if (this.detectors.put(d.kind(), d) != null) {
        throw new IllegalStateException("two detectors for " + d.kind());
      }
    }
    this.transactions = transactions;
  }

  public List<ImportKind.View> kinds() {
    return java.util.Arrays.stream(ImportKind.values()).map(ImportKind::view).toList();
  }

  @Transactional(readOnly = true)
  public Result detect(List<MultipartFile> files) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES", Map.of("max", MAX_FILES));
    }
    if (files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_BYTES) {
      throw new ApiError(HttpStatus.CONTENT_TOO_LARGE, "FILES_TOO_LARGE", "FILES_TOO_LARGE",
          Map.of("maxMb", MAX_BYTES / 1024 / 1024));
    }
    List<String> accounts = transactions.findDistinctAccounts();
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

  private record Hit(ImportKind kind, int strength) {
  }

  /** one file against the accounts there */
  public FileResult detect(FileSample sample, List<String> accounts) {
    List<Hit> hits = new ArrayList<>();
    detectors.forEach((kind, d) -> {
      int strength;
      try {
        strength = d.detect(sample);
      } catch (RuntimeException e) {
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
        account = detectors.get(best.kind()).account(sample, accounts);
      } catch (RuntimeException e) {
        account = null;
      }
    }
    if (account != null && !account.fixed()) {
      if (account.candidates().size() > 1) {
        sure = false;
        reason = reason == null ? Reason.SEVERAL_ACCOUNTS : reason;
      } else if (account.name() == null) {
        reason = reason == null ? Reason.NO_ACCOUNT : reason;
      }
    }
    return new FileResult(sample.name(), best.kind(), sure, others, account, reason);
  }
}
