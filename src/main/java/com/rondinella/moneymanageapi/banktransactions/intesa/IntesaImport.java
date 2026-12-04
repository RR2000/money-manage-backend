package com.rondinella.moneymanageapi.banktransactions.intesa;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.banktransactions.RevolutMerge;
import com.rondinella.moneymanageapi.banktransactions.RevolutMergeImport;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Doubt;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Movement;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Part;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Section;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Statement;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Intesa Sanpaolo quarterly statements (PDF, one or many) merged into an account: every quarter is read
 * ({@link IntesaPdf}, {@link IntesaStatement}) and checked first: the movements add up to the bank's totals, the
 * opening plus the credits less the debits is the closing, the opening is the closing of the quarter before (when that
 * one is in the same request). A quarter that does not reconcile, or has a line that cannot be read, is listed with its
 * doubtful lines and not imported. The movements of the quarters that reconcile are then merged like a Revolut
 * statement ({@link RevolutMergeImport}): only the missing ones are added, by default only a dry run. The XME
 * Salvadanaio goes to its own account.
 */
@Service
public class IntesaImport {

  public static final String DEFAULT_SALVADANAIO = "Intesa Salvadanaio";
  public static final int MAX_FILES = 60;
  static final String CURRENT = "Current";
  static final String SALVADANAIO = "Salvadanaio";

  /**
   * The checks of one section: {@code null} when not made (no closing printed, no quarter before in the request).
   * {@code closingPrinted} false: the closing is worked out from the opening and the movements.
   */
  public record SectionView(Part part, int movements, BigDecimal opening, BigDecimal debits, BigDecimal credits,
                            BigDecimal bankDebits, BigDecimal bankCredits, BigDecimal closing, boolean closingPrinted,
                            Boolean totalsOk, Boolean balanceOk, Boolean chainOk, List<Doubt> doubtful) {
  }

  /**
   * One file: its quarter and period, how it was read, whether it reconciles ({@code ok}: then it is imported) and
   * why not ({@code problems}: UNREADABLE, NOT_A_STATEMENT, DUPLICATE, NO_OPENING, NO_TOTALS, TOTALS, BALANCE,
   * CHAIN, DOUBTFUL).
   */
  public record QuarterView(String file, String quarter, LocalDate from, LocalDate to, IntesaPdf.Kind kind,
                            boolean ok, List<String> problems, List<SectionView> sections) {
  }

  /** the quarters (by date) and the merge of each account; a merge is null when it has nothing to merge */
  public record Result(boolean dryRun, List<QuarterView> quarters, int quartersOk, RevolutMergeImport.Result account,
                       RevolutMergeImport.Result salvadanaio) {
  }

  /** a file read: its name and statement, or why it could not be read */
  public record Read(String file, Statement statement) {
  }

  private final RevolutMergeImport merge;
  private final BankTransactionRepository transactions;
  private final ImportLog log;

  public IntesaImport(RevolutMergeImport merge, BankTransactionRepository transactions, ImportLog log) {
    this.merge = merge;
    this.transactions = transactions;
    this.log = log;
  }

  @Transactional
  public Result importStatements(List<MultipartFile> files, String accountId, String newAccount,
                                 String salvadanaioAccount, boolean dryRun) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES");
    }
    RevolutMergeImport.Target account = merge.target(accountId, newAccount);
    RevolutMergeImport.Target salvadanaio = salvadanaio(salvadanaioAccount);
    if (salvadanaio.account().equalsIgnoreCase(account.account())) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "SAME_ACCOUNT", "SAME_ACCOUNT");
    }
    List<Read> read = new ArrayList<>();
    for (MultipartFile f : files) {
      String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
      Statement s;
      try {
        s = IntesaStatement.parse(IntesaPdf.read(f.getBytes()));
      } catch (Exception e) {
        s = null;
      }
      read.add(new Read(name, s));
    }
    List<QuarterView> quarters = check(read);
    Map<Part, List<RevolutMerge.Row>> rows = rows(read, quarters);
    RevolutMergeImport.Result accountResult = rows.get(Part.ACCOUNT).isEmpty() ? null
        : merge.merge(account, rows.get(Part.ACCOUNT), CURRENT, dryRun);
    RevolutMergeImport.Result salvadanaioResult = rows.get(Part.SALVADANAIO).isEmpty() ? null
        : merge.merge(salvadanaio, rows.get(Part.SALVADANAIO), SALVADANAIO, dryRun);
    if (!dryRun) {
      int ok = (int) quarters.stream().filter(QuarterView::ok).count();
      List<RevolutMergeImport.Result> merged = java.util.stream.Stream.of(accountResult, salvadanaioResult)
          .filter(java.util.Objects::nonNull).toList();
      log.record(ImportKind.INTESA_PDF.name(),
          files.stream().map(f -> f.getOriginalFilename() == null ? "" : f.getOriginalFilename()).toList(),
          account.account(), merged.stream().mapToInt(RevolutMergeImport.Result::added).sum(),
          merged.stream().mapToInt(RevolutMergeImport.Result::matched).sum(),
          merged.stream().mapToInt(RevolutMergeImport.Result::ambiguous).sum(), ok == quarters.size(),
          "quarters ok " + ok + "/" + quarters.size()
              + (salvadanaioResult == null ? "" : ", salvadanaio " + salvadanaio.account()));
    }
    return new Result(dryRun, quarters, (int) quarters.stream().filter(QuarterView::ok).count(), accountResult,
        salvadanaioResult);
  }

  /** the account of the Salvadanaio, by its name: the one that is there, else a new one */
  private RevolutMergeImport.Target salvadanaio(String name) {
    String wanted = name == null || name.isBlank() ? DEFAULT_SALVADANAIO : name.strip();
    if (wanted.length() > 100) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "ACCOUNT_NAME", "ACCOUNT_NAME");
    }
    return transactions.findDistinctAccounts().stream().filter(a -> a.equalsIgnoreCase(wanted)).findFirst()
        .map(a -> new RevolutMergeImport.Target(a, false)).orElse(new RevolutMergeImport.Target(wanted, true));
  }

  /**
   * The checks of the statements, in the order of their periods (the files that cannot be read first). The list is
   * parallel to {@code read} once sorted the same way: {@link #order}.
   */
  public static List<QuarterView> check(List<Read> read) {
    List<QuarterView> out = new ArrayList<>();
    Map<Part, BigDecimal> previousClosing = new EnumMap<>(Part.class);
    Map<Part, LocalDate> previousTo = new EnumMap<>(Part.class);
    Set<String> seen = new HashSet<>();
    for (Read r : order(read)) {
      Statement s = r.statement();
      if (s == null) {
        out.add(new QuarterView(r.file(), null, null, null, null, false, List.of("UNREADABLE"), List.of()));
        continue;
      }
      if (s.account() == null || s.from() == null) {
        out.add(new QuarterView(r.file(), null, null, null, s.kind(), false, List.of("NOT_A_STATEMENT"), List.of()));
        continue;
      }
      if (!seen.add(s.from() + "/" + s.to())) {
        out.add(new QuarterView(r.file(), s.quarter(), s.from(), s.to(), s.kind(), false, List.of("DUPLICATE"),
            List.of()));
        continue;
      }
      List<String> problems = new ArrayList<>();
      List<SectionView> sections = new ArrayList<>();
      for (Section sec : s.sections().values()) {
        BigDecimal debits = sec.debits();
        BigDecimal credits = sec.credits();
        Boolean totalsOk = sec.bankDebits() == null || sec.bankCredits() == null ? null
            : sec.bankDebits().compareTo(debits) == 0 && sec.bankCredits().compareTo(credits) == 0;
        Boolean balanceOk = sec.closing() == null || sec.opening() == null ? null
            : sec.opening().add(credits).subtract(debits).compareTo(sec.closing()) == 0;
        // the quarter before: only when it ends the day this one starts
        LocalDate before = previousTo.get(sec.part());
        Boolean chainOk = before == null || !before.equals(sec.openingDay()) || previousClosing.get(sec.part()) == null
            ? null : sec.opening() != null && sec.opening().compareTo(previousClosing.get(sec.part())) == 0;
        add(problems, sec.opening() == null, "NO_OPENING");
        add(problems, totalsOk == null, "NO_TOTALS");
        add(problems, Boolean.FALSE.equals(totalsOk), "TOTALS");
        add(problems, Boolean.FALSE.equals(balanceOk), "BALANCE");
        add(problems, Boolean.FALSE.equals(chainOk), "CHAIN");
        add(problems, !sec.doubts().isEmpty(), "DOUBTFUL");
        sections.add(new SectionView(sec.part(), sec.movements().size(), sec.opening(), debits, credits,
            sec.bankDebits(), sec.bankCredits(), sec.closingOrComputed(), sec.closing() != null, totalsOk, balanceOk,
            chainOk, sec.doubts()));
        previousClosing.put(sec.part(), sec.closingOrComputed());
        previousTo.put(sec.part(), sec.closingDay() != null ? sec.closingDay() : s.to());
      }
      out.add(new QuarterView(r.file(), s.quarter(), s.from(), s.to(), s.kind(), problems.isEmpty(),
          List.copyOf(problems), sections));
    }
    return out;
  }

  private static void add(List<String> problems, boolean when, String code) {
    if (when && !problems.contains(code)) {
      problems.add(code);
    }
  }

  /** the files that cannot be read first, then the statements by the first day of their period */
  public static List<Read> order(List<Read> read) {
    return read.stream().sorted(Comparator.comparing((Read r) -> r.statement() == null || r.statement().from() == null
        ? LocalDate.MIN : r.statement().from())).toList();
  }

  /**
   * The movements of the quarters that reconcile, as rows of a plain Revolut statement: the account as product
   * "Current", the Salvadanaio as "Salvadanaio", at noon of the day of the operation, each with the balance after it.
   */
  public static Map<Part, List<RevolutMerge.Row>> rows(List<Read> read, List<QuarterView> quarters) {
    Map<Part, List<RevolutMerge.Row>> out = new EnumMap<>(Part.class);
    out.put(Part.ACCOUNT, new ArrayList<>());
    out.put(Part.SALVADANAIO, new ArrayList<>());
    List<Read> ordered = order(read);
    for (int i = 0; i < ordered.size(); i++) {
      if (!quarters.get(i).ok()) {
        continue;
      }
      for (Section sec : ordered.get(i).statement().sections().values()) {
        List<RevolutMerge.Row> list = out.get(sec.part());
        BigDecimal balance = sec.opening();
        for (Movement m : sec.movements()) {
          balance = balance.add(m.amount());
          var at = m.day().atTime(12, 0);
          list.add(new RevolutMerge.Row(list.size() + 1, "BANK", sec.part() == Part.ACCOUNT ? CURRENT : SALVADANAIO,
              at, at, m.description(), m.amount(), BigDecimal.ZERO, "EUR", "COMPLETED", balance));
        }
      }
    }
    return out;
  }
}
