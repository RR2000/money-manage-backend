package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.categories.Categorizer;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * A Revolut statement merged into an account that is there ({@link RevolutMerge}): a dry run says what is already in
 * the account, what is missing and what cannot be told; the real run adds only the missing rows. A movement that is
 * there is never changed or deleted. After the rows are added the balances of the account are worked out again from
 * its balance of today (unchanged), which also finds the transfers again and rebuilds the derived savings accounts.
 * <p>A savings statement ({@link RevolutMerge#SAVINGS_PRODUCT}) merged into a derived savings account (the estimate
 * built from the current account's transfers) replaces the estimate from its first day ({@code estimateFrom}): from then
 * on the account is the statement. With the file's balances, every day of the statement is checked against the balance
 * the account has after the merge ({@code balanceDays}, {@code balanceMismatches}, the first mismatch).
 */
@Service
public class RevolutMergeImport {

  public static final int MAX_LISTED = 200;

  public record RowView(int line, LocalDate day, String description, BigDecimal amount, String currency) {
  }

  /**
   * What the statement has: {@code rows} read, {@code matched} already in the account, {@code fresh} missing (added
   * when not a dry run), {@code ambiguous} left out for a look by hand, {@code skipped} not counted (by reason); the
   * missing ones' first and last day and totals in and out; the lists (at most {@link #MAX_LISTED} each).
   */
  public record Result(boolean dryRun, String account, String product, Map<String, Integer> products, int rows,
                       int matched, int fresh, int ambiguous,
                       Map<String, Integer> skipped, LocalDate firstFresh, LocalDate lastFresh, BigDecimal freshIn,
                       BigDecimal freshOut, List<RowView> freshRows, List<RowView> ambiguousRows, int added,
                       LocalDate estimateFrom, int balanceDays, int balanceMismatches, Mismatch firstMismatch) {
  }

  /** a day whose balance in the account is not the statement's */
  public record Mismatch(LocalDate day, BigDecimal statement, BigDecimal account) {
  }

  private final BankTransactionRepository transactions;
  private final BankTransactionService transactionService;
  private final Categorizer categorizer;
  private final com.rondinella.moneymanageapi.savings.DerivedAccounts derived;
  private final ImportLog log;

  public RevolutMergeImport(BankTransactionRepository transactions, BankTransactionService transactionService,
                            Categorizer categorizer,
                            @org.springframework.context.annotation.Lazy com.rondinella.moneymanageapi.savings.DerivedAccounts derived,
                            ImportLog log) {
    this.transactions = transactions;
    this.transactionService = transactionService;
    this.categorizer = categorizer;
    this.derived = derived;
    this.log = log;
  }

  /** the account the rows go into: its name, and whether it is made by the merge */
  public record Target(String account, boolean creating) {
  }

  /**
   * Into the account {@code accountId} (one that is there), or into a new account named {@code newAccount} (e.g. a
   * pocket the bank does not share: its balance of today is then the one of the last row of the file).
   */
  @Transactional
  public Result merge(MultipartFile file, String accountId, String newAccount, String product, boolean dryRun) {
    Target target = target(accountId, newAccount);
    List<RevolutMerge.Row> rows;
    try {
      rows = RevolutMerge.parse(new String(file.getBytes(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILE_UNREADABLE", "Cannot read the Revolut statement: " + e.getMessage(),
          Map.of("bank", "Revolut"), e);
    }
    Result result = merge(target, rows, product, dryRun);
    if (!dryRun) {
      boolean savings = RevolutMerge.SAVINGS_PRODUCT.equalsIgnoreCase(result.product());
      log.record((savings ? ImportKind.REVOLUT_SAVINGS : ImportKind.REVOLUT).name(),
          List.of(file.getOriginalFilename() == null ? "" : file.getOriginalFilename()), result.account(),
          result.added(), result.matched(), result.ambiguous(), true, "product " + result.product());
    }
    return result;
  }

  /** the account {@code accountId} (by the id of its page), or a new one named {@code newAccount} */
  public Target target(String accountId, String newAccount) {
    List<String> accounts = transactions.findDistinctAccounts();
    if (accountId == null || accountId.isBlank()) {
      String account = newAccount == null ? "" : newAccount.strip();
      if (account.isEmpty() || account.length() > 100) {
        throw new ApiError(HttpStatus.BAD_REQUEST, "ACCOUNT_NAME", "ACCOUNT_NAME");
      }
      if (accounts.stream().anyMatch(a -> a.equalsIgnoreCase(account))) {
        throw new ApiError(HttpStatus.CONFLICT, "ACCOUNT_EXISTS", "ACCOUNT_EXISTS");
      }
      return new Target(account, true);
    }
    return new Target(accounts.stream().filter(a -> AccountPages.idOf(a).equals(accountId)).findFirst()
        .orElseThrow(() -> new ApiError(HttpStatus.BAD_REQUEST, "ACCOUNT_NOT_FOUND", "ACCOUNT_NOT_FOUND")), false);
  }

  /**
   * The rows of {@code product} (null: the current account of the file) merged into the target: only the missing
   * ones added, and only when not a dry run.
   */
  @Transactional
  public Result merge(Target target, List<RevolutMerge.Row> rows, String product, boolean dryRun) {
    return merge(target, rows, product, dryRun, r -> true);
  }

  /**
   * The same; a missing row that {@code mayAdd} refuses is left out for a look by hand (ambiguous) instead of added:
   * e.g. a row in a period the account already has from a complete statement, which can only be one of its movements
   * with another day or text.
   */
  @Transactional
  public Result merge(Target target, List<RevolutMerge.Row> rows, String product, boolean dryRun,
                      java.util.function.Predicate<RevolutMerge.Row> mayAdd) {
    String account = target.account();
    boolean creating = target.creating();
    // the products of the file (sections of a statement), and the one merged: the one asked, else the current account
    Map<String, Integer> products = new java.util.TreeMap<>();
    rows.forEach(r -> products.merge(r.product(), 1, Integer::sum));
    String wanted = product != null && !product.isBlank() ? product.strip() : defaultProduct(products.keySet());
    List<BankTransaction> there = creating ? List.of() : transactions.findTransactionByAccountOrderByDatetimeDescIdDesc(account);
    List<RevolutMerge.Existing> existing = there.stream()
        .filter(t -> t.getSource() != BankTransaction.Source.DERIVED && t.getDatetime() != null && t.getAmount() != null)
        .map(t -> new RevolutMerge.Existing(t.getId(), t.getDatetime().toLocalDateTime(), t.getDescription(),
            t.getAmount(), t.getCurrency()))
        .toList();
    RevolutMerge.Plan found = RevolutMerge.plan(rows, existing, wanted);
    List<RevolutMerge.Row> ambiguousToo = new ArrayList<>(found.ambiguous());
    List<RevolutMerge.Row> mayBeAdded = new ArrayList<>();
    for (RevolutMerge.Row r : found.fresh()) {
      (mayAdd.test(r) ? mayBeAdded : ambiguousToo).add(r);
    }
    RevolutMerge.Plan plan = new RevolutMerge.Plan(mayBeAdded, found.matched(), ambiguousToo, found.skipped());

    List<RevolutMerge.Row> fresh = plan.fresh().stream().sorted(Comparator.comparing(RevolutMerge::dayOf)).toList();
    BigDecimal in = BigDecimal.ZERO;
    BigDecimal out = BigDecimal.ZERO;
    for (RevolutMerge.Row r : fresh) {
      if (r.amount().signum() > 0) {
        in = in.add(r.amount());
      } else {
        out = out.add(r.amount().negate());
      }
    }
    int added = 0;
    if (!dryRun && !fresh.isEmpty()) {
      // today's balance of the account stays as it is: the rows added are worked into the balances before it; a new
      // account takes the balance of the last row of its product in the file
      BigDecimal today = !there.isEmpty() ? there.getFirst().getCumulativeAmount()
          : rows.stream().filter(r -> r.product().equalsIgnoreCase(wanted) && r.balance() != null)
              .max(Comparator.comparing(RevolutMerge::dayOf).thenComparing(RevolutMerge.Row::line))
              .map(RevolutMerge.Row::balance).orElse(null);
      List<BankTransaction> news = new ArrayList<>();
      for (RevolutMerge.Row r : fresh) {
        BankTransaction t = new BankTransaction();
        t.setAccount(account);
        t.setDatetime(Timestamp.valueOf(RevolutMerge.dayOf(r)));
        t.setDescription(r.description());
        t.setAmount(r.amount());
        t.setFee(r.fee());
        t.setCurrency(r.currency());
        t.setSource(BankTransaction.Source.FILE);
        news.add(t);
      }
      categorizer.categorize(news);
      transactions.saveAllAndFlush(news);
      added = news.size();
      if (today != null) {
        transactionService.computeCumulativeAmount(account, today);
      }
    }
    // a savings statement into a derived savings account: the statement replaces the estimate from its first day
    List<RevolutMerge.Row> mine = rows.stream().filter(r -> r.product().equalsIgnoreCase(wanted)
        && "COMPLETED".equalsIgnoreCase(r.state())).sorted(Comparator.comparing(RevolutMerge::dayOf)
        .thenComparing(RevolutMerge.Row::line)).toList();
    LocalDate estimateFrom = null;
    if (RevolutMerge.SAVINGS_PRODUCT.equalsIgnoreCase(wanted) && !mine.isEmpty() && derived.byName(account).isPresent()) {
      RevolutMerge.Row first = mine.getFirst();
      estimateFrom = RevolutMerge.dayOf(first).toLocalDate();
      BigDecimal opening = first.balance() == null ? null : first.balance().subtract(first.amount());
      if (!dryRun) {
        derived.statementImported(account, estimateFrom, opening);
      }
    }
    // every day of the file with a balance, against the account's balance at the end of that day (after the merge)
    int days = 0;
    int mismatches = 0;
    Mismatch firstMismatch = null;
    if (!dryRun && mine.stream().anyMatch(r -> r.balance() != null)) {
      java.util.TreeMap<LocalDate, BigDecimal> expected = new java.util.TreeMap<>();
      mine.forEach(r -> {
        if (r.balance() != null) {
          expected.put(RevolutMerge.dayOf(r).toLocalDate(), r.balance());
        }
      });
      java.util.TreeMap<LocalDate, BigDecimal> actual = new java.util.TreeMap<>();
      for (BankTransaction t : transactions.findTransactionByAccountOrderByDatetimeAscIdAsc(account)) {
        if (t.getDatetime() != null && t.getCumulativeAmount() != null) {
          actual.put(t.getDatetime().toLocalDateTime().toLocalDate(), t.getCumulativeAmount());
        }
      }
      for (java.util.Map.Entry<LocalDate, BigDecimal> e : expected.entrySet()) {
        days++;
        java.util.Map.Entry<LocalDate, BigDecimal> a = actual.floorEntry(e.getKey());
        BigDecimal have = a == null ? BigDecimal.ZERO : a.getValue();
        if (have.compareTo(e.getValue()) != 0) {
          mismatches++;
          if (firstMismatch == null) {
            firstMismatch = new Mismatch(e.getKey(), e.getValue(), have);
          }
        }
      }
    }
    return new Result(dryRun, account, wanted, products, rows.size(), plan.matched().size(), fresh.size(),
        plan.ambiguous().size(),
        plan.skipped(), fresh.isEmpty() ? null : RevolutMerge.dayOf(fresh.getFirst()).toLocalDate(),
        fresh.isEmpty() ? null : RevolutMerge.dayOf(fresh.getLast()).toLocalDate(), in, out, views(fresh),
        views(plan.ambiguous()), added, estimateFrom, days, mismatches, firstMismatch);
  }

  /**
   * The product merged when none is asked: the current account of the file ("Current" in the plain export, the first
   * "Personal Account (EUR...)" section of a statement), else the first product (sorted).
   */
  public static String defaultProduct(java.util.Collection<String> products) {
    java.util.SortedSet<String> sorted = new java.util.TreeSet<>(products);
    return sorted.contains("Current") ? "Current"
        : sorted.stream().filter(p -> p.startsWith("Personal Account (EUR")).findFirst()
            .orElse(sorted.isEmpty() ? "Current" : sorted.first());
  }

  private static List<RowView> views(List<RevolutMerge.Row> rows) {
    return rows.stream().limit(MAX_LISTED).map(r -> new RowView(r.line(), RevolutMerge.dayOf(r).toLocalDate(),
        r.description(), r.amount(), r.currency())).toList();
  }
}
