package com.rondinella.moneymanageapi.savings;

import com.rondinella.moneymanageapi.banktransactions.AccountBalancesChanged;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.transfers.Transfers;
import com.rondinella.moneymanageapi.banktransactions.BankTransactionService;
import com.rondinella.moneymanageapi.common.ApiError;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * Derived savings accounts: a savings pocket the bank does not share through open banking (e.g. a Revolut deposit,
 * where the consent shows only the current account), rebuilt from what its source account shows.
 * <ul>
 *   <li>The source account's movements whose description contains one of the account's texts are the transfers: each
 *   gets a MIRROR row in the derived account (opposite sign), and both are marked as internal transfers (not spending,
 *   not income on the account pages and in the categories).</li>
 *   <li>An opening balance at a date (OPENING row): transfers before that day are not counted.</li>
 *   <li>With a yearly rate, every complete month gets an INTEREST row, estimated: month-end balance times rate / 12.</li>
 *   <li>"Set the real balance" at a day: a CORRECTION row on that day brings the rebuilt balance to it; later months
 *   go on from the real one.</li>
 *   <li>Rows of the account itself (not derived, e.g. the real interest merged from a statement) stay as they are and
 *   count in the balance, the corrections and the estimated interest.</li>
 * </ul>
 * <li>When the account's own statement is imported ({@link #statementImported}) the estimate stops on the statement's
 * first day: no mirrors, opening, corrections or estimated interest from that day; the running balance is brought to the
 * statement's balance before its first row; the statement's rows make the rest. Its transfers are still the source's
 * own-account transfers.</li>
 * Every row of the derived account (source DERIVED) is written again from scratch at each rebuild: after a change of
 * the account and whenever the source account's balances are rebuilt (import, bank sync: {@link AccountBalancesChanged}).
 */
@Service
public class DerivedAccounts {

  public static final int MAX_ACCOUNTS = 20;
  public static final int MAX_PATTERNS = 10;
  static final BigDecimal MAX_RATE = new BigDecimal("20");
  static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000");
  static final String INTEREST_TEXT = "Interest (estimated)";
  static final String CORRECTION_TEXT = "Balance correction";
  static final String OPENING_TEXT = "Opening balance";

  /** What the user sends to create or change one. */
  public record Request(String name, String sourceAccount, List<String> patterns, BigDecimal annualRate,
                        BigDecimal openingBalance, LocalDate openingDate) {
  }

  public record BalanceRequest(LocalDate day, BigDecimal balance) {
  }

  public record Checkpoint(long id, LocalDate day, BigDecimal balance) {
  }

  /**
   * One derived account: its settings, the real balances given, its rebuilt balance, how many transfers were found and
   * the id of its page.
   */
  public record View(long id, String name, String accountId, String sourceAccount, String sourceAccountId,
                     List<String> patterns, BigDecimal annualRate, BigDecimal openingBalance, LocalDate openingDate,
                     String currency, BigDecimal balance, long transfers, BigDecimal estimatedInterest,
                     List<Checkpoint> realBalances) {
  }

  private final DerivedAccountRepository accounts;
  private final DerivedAccountBalanceRepository balances;
  private final BankTransactionRepository transactions;
  private final BankTransactionService transactionService;
  private final EntityManager em;
  private final Transfers transfers;

  public DerivedAccounts(DerivedAccountRepository accounts, DerivedAccountBalanceRepository balances,
                         BankTransactionRepository transactions, BankTransactionService transactionService,
                         EntityManager em, @Lazy Transfers transfers) {
    this.accounts = accounts;
    this.balances = balances;
    this.transactions = transactions;
    this.transactionService = transactionService;
    this.em = em;
    this.transfers = transfers;
  }

  @Transactional(readOnly = true)
  public List<View> list() {
    return accounts.findAll().stream()
        .sorted(Comparator.comparing((DerivedAccount d) -> d.getName().toLowerCase(Locale.ROOT)))
        .map(this::view).toList();
  }

  @Transactional
  public View create(Request request) {
    if (accounts.count() >= MAX_ACCOUNTS) {
      throw bad("DERIVED_TOO_MANY", "Too many derived accounts");
    }
    DerivedAccount d = new DerivedAccount();
    apply(d, request, true);
    accounts.save(d);
    rebuild(d);
    transfers.detect();
    return view(d);
  }

  @Transactional
  public View update(long id, Request request) {
    DerivedAccount d = accounts.findById(id).orElseThrow(NoSuchElementException::new);
    String oldName = d.getName();
    String oldSource = d.getSourceAccount();
    apply(d, request, false);
    if (!oldName.equals(d.getName())) {
      deleteRows(oldName);
    }
    accounts.saveAndFlush(d);
    rebuild(d);
    transfers.detect();
    return view(d);
  }

  /** The derived account goes with every row and balance it had; the source's transfers are ordinary movements again. */
  @Transactional
  public void delete(long id) {
    DerivedAccount d = accounts.findById(id).orElseThrow(NoSuchElementException::new);
    deleteRows(d.getName());
    accounts.delete(d);
    accounts.flush();
    // the source's transfers are found again without this one (they may still be transfers for another reason)
    transfers.detect();
  }

  /** "The real balance at the end of {@code day} (today if none) was {@code balance}"; the same day again replaces it. */
  @Transactional
  public View setBalance(long id, BalanceRequest request) {
    DerivedAccount d = accounts.findById(id).orElseThrow(NoSuchElementException::new);
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate day = request == null || request.day() == null ? today : request.day();
    BigDecimal balance = request == null ? null : money(request.balance(), "DERIVED_BALANCE", true);
    if (balance == null) {
      throw bad("DERIVED_BALANCE", "The balance is missing");
    }
    if (day.isAfter(today) || (d.getOpeningDate() != null && day.isBefore(d.getOpeningDate()))) {
      throw bad("DERIVED_BALANCE_DAY", "The day is in the future or before the opening date");
    }
    DerivedAccountBalance b = balances.findByDerivedIdAndDay(id, day).orElseGet(DerivedAccountBalance::new);
    b.setDerivedId(id);
    b.setDay(day);
    b.setBalance(balance);
    balances.save(b);
    rebuild(d);
    return view(d);
  }

  @Transactional
  public View deleteBalance(long id, long balanceId) {
    DerivedAccount d = accounts.findById(id).orElseThrow(NoSuchElementException::new);
    DerivedAccountBalance b = balances.findById(balanceId).filter(x -> x.getDerivedId().equals(id))
        .orElseThrow(NoSuchElementException::new);
    balances.delete(b);
    rebuild(d);
    return view(d);
  }

  /**
   * The account's own statement was imported, from {@code from}, with {@code opening} the balance before its first row:
   * the estimate stops on that day (an earlier statement moves the day back). Nothing when no derived account has that
   * name. Whether one was.
   */
  @Transactional
  public boolean statementImported(String account, LocalDate from, BigDecimal opening) {
    DerivedAccount d = accounts.findAll().stream().filter(x -> x.getName().equals(account)).findFirst().orElse(null);
    if (d == null || from == null) {
      return false;
    }
    if (d.getStatementFrom() == null || from.isBefore(d.getStatementFrom())) {
      d.setStatementFrom(from);
      d.setStatementOpening(opening);
      accounts.save(d);
    }
    rebuild(d);
    transfers.detect();
    return true;
  }

  /** the derived account with this name, if any (its estimate and whether a statement replaced part of it) */
  public java.util.Optional<DerivedAccount> byName(String account) {
    return accounts.findAll().stream().filter(x -> x.getName().equals(account)).findFirst();
  }

  /** The source account's movements changed: its derived accounts are rebuilt, in the same transaction. */
  @EventListener
  public void sourceChanged(AccountBalancesChanged event) {
    for (DerivedAccount d : accounts.findBySourceAccount(event.account())) {
      rebuild(d);
    }
  }

  // --- rebuild ------------------------------------------------------------------------------------------------

  /** A row to write into the derived account. */
  /** {@code kind} null: a row of the account itself, counted but not written again */
  record Row(LocalDateTime at, BigDecimal amount, BankTransaction.DerivedKind kind, String description, Long mirrorOf) {
  }

  /**
   * Every row of the derived account written again: the mirrors of the source's transfers, the opening, the corrections
   * to the real balances and the estimated interest of every complete month; then its balances.
   */
  void rebuild(DerivedAccount d) {
    deleteRows(d.getName());
    List<BankTransaction> source = transactions.findTransactionByAccountOrderByDatetimeAscIdAsc(d.getSourceAccount());
    List<Row> rows = new ArrayList<>();
    LocalDate from = d.getStatementFrom();
    for (BankTransaction t : source) {
      if (from != null && !t.getDatetime().toLocalDateTime().toLocalDate().isBefore(from)) {
        continue;
      }
      if (isTransferOf(d, t)) {
        rows.add(new Row(t.getDatetime().toLocalDateTime(), t.getAmount().negate(), BankTransaction.DerivedKind.MIRROR,
            (t.getAmount().signum() < 0 ? "From " : "To ") + d.getSourceAccount(), t.getId()));
      }
    }
    if (d.getOpeningBalance() != null && d.getOpeningDate() != null && (from == null || d.getOpeningDate().isBefore(from))) {
      rows.add(new Row(d.getOpeningDate().atStartOfDay(), d.getOpeningBalance(), BankTransaction.DerivedKind.OPENING,
          OPENING_TEXT, null));
    }
    // the account's own rows (e.g. the real interest from a statement): kept as they are, counted in the balance
    for (BankTransaction t : transactions.findTransactionByAccountOrderByDatetimeAscIdAsc(d.getName())) {
      if (t.getSource() != BankTransaction.Source.DERIVED && t.getAmount() != null && t.getDatetime() != null) {
        rows.add(new Row(t.getDatetime().toLocalDateTime(), t.getAmount(), null, t.getDescription(), null));
      }
    }
    List<Row> all = timeline(rows, balances.findByDerivedIdOrderByDayAsc(d.getId()), d.getAnnualRate(),
        LocalDate.now(AccountPages.ZONE), from, d.getStatementOpening());
    BigDecimal balance = BigDecimal.ZERO;
    List<BankTransaction> out = new ArrayList<>();
    for (Row r : all) {
      balance = balance.add(r.amount());
      if (r.kind() == null) {
        continue;
      }
      BankTransaction t = new BankTransaction();
      t.setAccount(d.getName());
      t.setDatetime(Timestamp.valueOf(r.at()));
      t.setDescription(r.description());
      t.setAmount(r.amount());
      t.setFee(BigDecimal.ZERO);
      t.setCurrency(d.getCurrency());
      t.setSource(BankTransaction.Source.DERIVED);
      t.setDerivedKind(r.kind());
      t.setMirrorOf(r.mirrorOf());
      t.setInternalTransfer(r.kind() == BankTransaction.DerivedKind.MIRROR);
      out.add(t);
    }
    transactions.saveAllAndFlush(out);
    transactionService.computeCumulativeAmount(d.getName(), balance);
  }

  /**
   * The rows in time order with the corrections and the interest: walking day by day through the movements, at the end
   * of a day with a real balance a CORRECTION brings the running balance to it; at the end of every complete month
   * (before {@code today}'s month) with a rate and a positive balance, an INTEREST row of balance * rate / 100 / 12.
   */
  static List<Row> timeline(List<Row> movements, List<DerivedAccountBalance> real, BigDecimal annualRate,
                            LocalDate today) {
    return timeline(movements, real, annualRate, today, null, null);
  }

  /**
   * The same, with the account's own statement from {@code statementFrom}: from that day no corrections and no
   * estimated interest; at its start a CORRECTION brings the running balance to {@code statementOpening}.
   */
  static List<Row> timeline(List<Row> movements, List<DerivedAccountBalance> real, BigDecimal annualRate,
                            LocalDate today, LocalDate statementFrom, BigDecimal statementOpening) {
    List<Row> sorted = new ArrayList<>(movements);
    sorted.sort(Comparator.comparing(Row::at));
    LocalDate start = sorted.isEmpty() ? null : sorted.get(0).at().toLocalDate();
    for (DerivedAccountBalance b : real) {
      if (start == null || b.getDay().isBefore(start)) {
        start = b.getDay();
      }
    }
    List<Row> result = new ArrayList<>();
    if (start == null) {
      return result;
    }
    List<DerivedAccountBalance> checkpoints = new ArrayList<>(real);
    checkpoints.sort(Comparator.comparing(DerivedAccountBalance::getDay));
    BigDecimal running = BigDecimal.ZERO;
    int next = 0;
    int nextCheckpoint = 0;
    YearMonth current = YearMonth.from(today);
    boolean rate = annualRate != null && annualRate.signum() > 0;
    if (statementFrom != null && statementFrom.isBefore(start)) {
      start = statementFrom;
    }
    for (LocalDate day = start; !day.isAfter(today); day = day.plusDays(1)) {
      LocalDateTime endOfDay = day.atTime(LocalTime.of(23, 59, 59));
      boolean estimate = statementFrom == null || day.isBefore(statementFrom);
      if (statementFrom != null && day.equals(statementFrom) && statementOpening != null) {
        BigDecimal diff = statementOpening.subtract(running);
        if (diff.signum() != 0) {
          result.add(new Row(day.atStartOfDay(), diff, BankTransaction.DerivedKind.CORRECTION, CORRECTION_TEXT, null));
          running = running.add(diff);
        }
      }
      while (next < sorted.size() && !sorted.get(next).at().isAfter(endOfDay)) {
        Row r = sorted.get(next++);
        result.add(r);
        running = running.add(r.amount());
      }
      while (nextCheckpoint < checkpoints.size() && checkpoints.get(nextCheckpoint).getDay().equals(day)) {
        BigDecimal diff = checkpoints.get(nextCheckpoint++).getBalance().subtract(running);
        if (diff.signum() != 0 && estimate) {
          result.add(new Row(endOfDay, diff, BankTransaction.DerivedKind.CORRECTION, CORRECTION_TEXT, null));
          running = running.add(diff);
        }
      }
      if (rate && estimate && day.equals(YearMonth.from(day).atEndOfMonth()) && YearMonth.from(day).isBefore(current)
          && running.signum() > 0) {
        BigDecimal interest = running.multiply(annualRate).divide(new BigDecimal("1200"), 2, RoundingMode.HALF_EVEN);
        if (interest.signum() > 0) {
          result.add(new Row(endOfDay, interest, BankTransaction.DerivedKind.INTEREST, INTEREST_TEXT, null));
          running = running.add(interest);
        }
      }
    }
    while (next < sorted.size()) {
      result.add(sorted.get(next++));
    }
    return result;
  }

  /** The rows written for a derived account away (its daily balances are written again by the rebuild). */
  private void deleteRows(String name) {
    em.flush();
    em.createQuery("DELETE FROM BankTransaction t WHERE t.account = :a AND t.source = :derived")
        .setParameter("a", name).setParameter("derived", BankTransaction.Source.DERIVED).executeUpdate();
  }

  /** a movement of the source that is a transfer of {@code d}: its text matches, from the opening date on */
  public static boolean isTransferOf(DerivedAccount d, BankTransaction t) {
    if (t.getAmount() == null || t.getDatetime() == null || t.getSource() == BankTransaction.Source.DERIVED
        || !d.getSourceAccount().equals(t.getAccount())) {
      return false;
    }
    if (d.getOpeningDate() != null && t.getDatetime().toLocalDateTime().isBefore(d.getOpeningDate().atStartOfDay())) {
      return false;
    }
    return matches(patterns(d.getPatterns()), t.getDescription());
  }

  // --- checks -------------------------------------------------------------------------------------------------

  private void apply(DerivedAccount d, Request r, boolean creating) {
    if (r == null) {
      throw bad("BAD_BODY", "Bad request body");
    }
    String name = r.name() == null ? "" : r.name().strip();
    if (name.isEmpty() || name.length() > 100) {
      throw bad("DERIVED_NAME", "Name: 1-100 characters");
    }
    String source = r.sourceAccount() == null ? "" : r.sourceAccount().strip();
    if (!transactions.findDistinctAccounts().contains(source) || isDerived(source)) {
      throw bad("DERIVED_SOURCE", "The source account does not exist");
    }
    if (name.equalsIgnoreCase(source)) {
      throw bad("DERIVED_NAME", "The name is the source account's");
    }
    accounts.findByNameIgnoreCase(name).filter(other -> !Objects.equals(other.getId(), d.getId())).ifPresent(other -> {
      throw new ApiError(HttpStatus.CONFLICT, "DERIVED_NAME_TAKEN", "Another derived account has this name");
    });
    boolean nameChanges = creating || !name.equals(d.getName());
    if (nameChanges && transactions.findDistinctAccounts().stream().anyMatch(a -> a.equalsIgnoreCase(name))) {
      throw new ApiError(HttpStatus.CONFLICT, "DERIVED_NAME_TAKEN", "A money account has this name");
    }
    if (accounts.existsBySourceAccount(name)) {
      throw bad("DERIVED_NAME", "The name is the source of another derived account");
    }
    List<String> patterns = r.patterns() == null ? List.of() : r.patterns().stream().filter(Objects::nonNull)
        .map(String::strip).filter(p -> !p.isEmpty()).distinct().toList();
    if (patterns.isEmpty() || patterns.size() > MAX_PATTERNS
        || patterns.stream().anyMatch(p -> p.length() < 3 || p.length() > 100 || p.contains("\n"))) {
      throw bad("DERIVED_PATTERNS", "1-" + MAX_PATTERNS + " texts of 3-100 characters");
    }
    BigDecimal rate = r.annualRate();
    if (rate != null && (rate.signum() < 0 || rate.compareTo(MAX_RATE) > 0 || rate.stripTrailingZeros().scale() > 3)) {
      throw bad("DERIVED_RATE", "Rate: 0-20 % with at most 3 decimals");
    }
    BigDecimal opening = money(r.openingBalance(), "DERIVED_OPENING", false);
    if ((opening == null) != (r.openingDate() == null)) {
      throw bad("DERIVED_OPENING", "Opening balance and date go together");
    }
    if (r.openingDate() != null && r.openingDate().isAfter(LocalDate.now(AccountPages.ZONE))) {
      throw bad("DERIVED_OPENING", "The opening date is in the future");
    }
    d.setName(name);
    d.setSourceAccount(source);
    d.setPatterns(String.join("\n", patterns));
    d.setAnnualRate(rate == null || rate.signum() == 0 ? null : rate);
    d.setOpeningBalance(opening);
    d.setOpeningDate(r.openingDate());
    d.setCurrency(currencyOf(source));
  }

  private boolean isDerived(String account) {
    return accounts.findByNameIgnoreCase(account).isPresent();
  }

  private String currencyOf(String account) {
    for (Object[] row : transactions.countByAccountAndCurrency()) {
      if (account.equals(row[0])) {
        return (String) row[1];
      }
    }
    return "EUR";
  }

  /** an amount with at most 2 decimals, not negative unless {@code allowNegative}, within the limit; null stays null */
  private static BigDecimal money(BigDecimal value, String code, boolean allowNegative) {
    if (value == null) {
      return null;
    }
    if ((!allowNegative && value.signum() < 0) || value.abs().compareTo(MAX_AMOUNT) > 0
        || value.stripTrailingZeros().scale() > 2) {
      throw bad(code, "Amount: at most 2 decimals, within 100,000,000");
    }
    return value;
  }

  static List<String> patterns(String stored) {
    return stored == null ? List.of() : stored.lines().map(String::strip).filter(p -> !p.isEmpty()).toList();
  }

  static boolean matches(List<String> patterns, String description) {
    if (description == null) {
      return false;
    }
    String d = description.toLowerCase(Locale.ROOT);
    return patterns.stream().anyMatch(p -> d.contains(p.toLowerCase(Locale.ROOT)));
  }

  private static ApiError bad(String code, String message) {
    return new ApiError(HttpStatus.BAD_REQUEST, code, message);
  }

  // --- view ---------------------------------------------------------------------------------------------------

  private View view(DerivedAccount d) {
    Object[] counts = em.createQuery("SELECT count(CASE WHEN t.derivedKind = :mirror THEN 1 END), "
            + "coalesce(sum(CASE WHEN t.derivedKind = :interest THEN t.amount ELSE 0 END), 0) "
            + "FROM BankTransaction t WHERE t.account = :a", Object[].class)
        .setParameter("mirror", BankTransaction.DerivedKind.MIRROR)
        .setParameter("interest", BankTransaction.DerivedKind.INTEREST)
        .setParameter("a", d.getName()).getSingleResult();
    BankTransaction newest = transactions.findFirstByAccountOrderByDatetimeDescIdDesc(d.getName());
    List<Checkpoint> real = balances.findByDerivedIdOrderByDayAsc(d.getId()).stream()
        .map(b -> new Checkpoint(b.getId(), b.getDay(), b.getBalance())).toList();
    return new View(d.getId(), d.getName(), AccountPages.idOf(d.getName()), d.getSourceAccount(),
        AccountPages.idOf(d.getSourceAccount()), patterns(d.getPatterns()), d.getAnnualRate(), d.getOpeningBalance(),
        d.getOpeningDate(), d.getCurrency(), newest == null ? BigDecimal.ZERO : newest.getCumulativeAmount(),
        ((Number) counts[0]).longValue(), (BigDecimal) counts[1], real);
  }

  /** for the tests and the account pages: the names of the derived accounts */
  @Transactional(readOnly = true)
  public Map<String, Long> names() {
    Map<String, Long> names = new java.util.HashMap<>();
    accounts.findAll().forEach(d -> names.put(d.getName(), d.getId()));
    return names;
  }
}
