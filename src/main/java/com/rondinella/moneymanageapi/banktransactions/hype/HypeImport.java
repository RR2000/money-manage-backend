package com.rondinella.moneymanageapi.banktransactions.hype;

import com.rondinella.moneymanageapi.banktransactions.RevolutMerge;
import com.rondinella.moneymanageapi.banktransactions.RevolutMergeImport;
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
import java.util.List;

/**
 * Hype yearly statements (PDF) merged into an account ({@link RevolutMergeImport}): each file is read and checked (the
 * opening plus its movements make the closing); the movements of the files that add up are merged, only the missing
 * ones added, nothing there changed. A dry run says what would happen.
 */
@Service
public class HypeImport {

  public static final int MAX_FILES = 20;
  /** the rows of a Hype statement go in as the current account of a Revolut file */
  static final String PRODUCT = "Current";

  /**
   * one file: its format, period, balances (a yearly statement) or totals in and out (a list), movements and whether
   * they add up; {@code error}: why it could not be read or is left out
   */
  public record FileView(String file, HypeStatement.Format format, LocalDate from, LocalDate to, BigDecimal opening,
                         BigDecimal closing, BigDecimal totalIn, BigDecimal totalOut, int movements, BigDecimal sum,
                         boolean ok, String error) {
  }

  /**
   * The balance of the account before its first movement ({@code accountFirst}, {@code accountOpening}) against what
   * the lists' movements before that day make from 0 ({@code fromFiles}): a list from the opening of the account must
   * give it; null when the account has no movement or no list was read.
   */
  public record OpeningCheck(LocalDate accountFirst, BigDecimal accountOpening, BigDecimal fromFiles, boolean matches) {
  }

  /**
   * {@code account}: the merge; a row of a list in the period the account already has (from its first to its last
   * movement) that matches none of them is left out as ambiguous, never added: there it can only be one of them with
   * another day or text.
   */
  public record Result(boolean dryRun, List<FileView> files, int filesOk, RevolutMergeImport.Result account,
                       OpeningCheck opening) {
  }

  private final RevolutMergeImport merge;
  private final com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository transactions;
  private final ImportLog log;

  public HypeImport(RevolutMergeImport merge,
                    com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository transactions,
                    ImportLog log) {
    this.merge = merge;
    this.transactions = transactions;
    this.log = log;
  }

  @Transactional
  public Result importStatements(List<MultipartFile> files, String accountId, String newAccount, boolean dryRun) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES");
    }
    RevolutMergeImport.Target target = merge.target(accountId, newAccount);
    List<FileView> views = new ArrayList<>();
    List<String> names = new ArrayList<>();
    List<HypeStatement.Statement> read = new ArrayList<>();
    for (MultipartFile f : files) {
      String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
      HypeStatement.Statement s;
      try {
        s = HypeStatement.read(f.getBytes());
      } catch (Exception e) {
        views.add(new FileView(name, null, null, null, null, null, null, null, 0, null, false, "UNREADABLE"));
        continue;
      }
      names.add(name);
      read.add(s);
    }
    // the files that add up, oldest first; one whose period overlaps a file taken before is left out (the same
    // movements twice, e.g. a list and the yearly statements of its years sent together)
    List<HypeStatement.Statement> good = new ArrayList<>();
    List<Integer> order = new ArrayList<>(java.util.stream.IntStream.range(0, read.size()).boxed().toList());
    order.sort(Comparator.comparing(i -> read.get(i).from() == null ? LocalDate.MIN : read.get(i).from()));
    for (int i : order) {
      HypeStatement.Statement s = read.get(i);
      boolean adds = !s.movements().isEmpty() && s.adds();
      boolean overlaps = adds && good.stream().anyMatch(g -> overlap(g, s));
      boolean ok = adds && !overlaps;
      views.add(new FileView(names.get(i), s.format(), s.from(), s.to(), s.opening(), s.closing(), s.totalIn(),
          s.totalOut(), s.movements().size(), s.sum(), ok,
          s.movements().isEmpty() ? "NO_MOVEMENTS" : !adds ? "DOES_NOT_ADD_UP" : overlaps ? "OVERLAPS" : null));
      if (ok) {
        good.add(s);
      }
    }
    List<RevolutMerge.Row> rows = rows(good);
    // the period the account has: a list's row in it that matches nothing is never added
    List<com.rondinella.moneymanageapi.banktransactions.BankTransaction> there = target.creating() ? List.of()
        : transactions.findTransactionByAccountOrderByDatetimeAscIdAsc(target.account()).stream()
            .filter(t -> t.getDatetime() != null && t.getAmount() != null
                && t.getSource() != com.rondinella.moneymanageapi.banktransactions.BankTransaction.Source.DERIVED)
            .toList();
    LocalDate first = there.isEmpty() ? null : there.getFirst().getDatetime().toLocalDateTime().toLocalDate();
    LocalDate last = there.isEmpty() ? null : there.getLast().getDatetime().toLocalDateTime().toLocalDate();
    java.util.function.Predicate<RevolutMerge.Row> mayAdd = r -> first == null || !LIST.equals(r.type())
        || RevolutMerge.dayOf(r).toLocalDate().isBefore(first) || RevolutMerge.dayOf(r).toLocalDate().isAfter(last);
    RevolutMergeImport.Result result = rows.isEmpty() ? null : merge.merge(target, rows, PRODUCT, dryRun, mayAdd);
    if (!dryRun) {
      boolean lists = !read.isEmpty() && read.stream().allMatch(s -> s.format() == HypeStatement.Format.MOVEMENTS);
      log.record((lists ? ImportKind.HYPE_LIST : ImportKind.HYPE_YEARLY).name(),
          files.stream().map(f -> f.getOriginalFilename() == null ? "" : f.getOriginalFilename()).toList(),
          target.account(), result == null ? 0 : result.added(), result == null ? 0 : result.matched(),
          result == null ? 0 : result.ambiguous(), good.size() == files.size(),
          "files ok " + good.size() + "/" + files.size());
    }
    return new Result(dryRun, views, good.size(), result, opening(good, there));
  }

  /** two files cover some of the same days (a yearly statement starts on the day the one before ends) */
  private static boolean overlap(HypeStatement.Statement a, HypeStatement.Statement b) {
    if (a.from() == null || a.to() == null || b.from() == null || b.to() == null) {
      return false;
    }
    return a.from().isBefore(b.to()) && b.from().isBefore(a.to());
  }

  /** what the lists make from 0 before the account's first movement, against the account's balance then */
  private static OpeningCheck opening(List<HypeStatement.Statement> good,
                                      List<com.rondinella.moneymanageapi.banktransactions.BankTransaction> there) {
    List<HypeStatement.Statement> lists = good.stream().filter(s -> s.format() == HypeStatement.Format.MOVEMENTS).toList();
    if (lists.isEmpty() || there.isEmpty() || there.getFirst().getCumulativeAmount() == null) {
      return null;
    }
    var t = there.getFirst();
    LocalDate first = t.getDatetime().toLocalDateTime().toLocalDate();
    BigDecimal opening = t.getCumulativeAmount().subtract(t.getAmount());
    BigDecimal fromFiles = lists.stream().flatMap(s -> s.movements().stream()).filter(m -> m.day().isBefore(first))
        .map(HypeStatement.Movement::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    return new OpeningCheck(first, opening, fromFiles, opening.compareTo(fromFiles) == 0);
  }

  /** the type of the rows of a list (the yearly statements' rows keep the types of a Revolut file) */
  static final String LIST = "HYPE_LIST";

  /**
   * the movements of the statements, oldest statement first, as rows of a Revolut file: a yearly statement's with its
   * running balance, at the day of the operation; a list's without a balance (it has none), at the day of the
   * operation, its booking day as the other day the row can match
   */
  static List<RevolutMerge.Row> rows(List<HypeStatement.Statement> statements) {
    List<RevolutMerge.Row> rows = new ArrayList<>();
    int line = 0;
    for (HypeStatement.Statement s : statements.stream().sorted(Comparator.comparing(HypeStatement.Statement::from))
        .toList()) {
      boolean list = s.format() == HypeStatement.Format.MOVEMENTS;
      BigDecimal balance = s.opening();
      for (HypeStatement.Movement m : s.movements()) {
        balance = balance == null ? null : balance.add(m.amount());
        var at = m.day().atTime(12, 0);
        var booked = list ? m.valueDay().atTime(12, 0) : at;
        String type = list ? LIST : m.amount().signum() < 0 ? "CARD_PAYMENT" : "TOPUP";
        rows.add(new RevolutMerge.Row(++line, type, PRODUCT, booked, at, m.description(), m.amount(), BigDecimal.ZERO,
            "EUR", "COMPLETED", balance));
      }
    }
    return rows;
  }
}
