package com.rondinella.moneymanageapi.categories;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.common.ApiError;
import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Fixed costs from the payments made: recurring payments found in the movements, offered as suggestions on the fixed
 * costs page, and turning a suggestion or a single movement into a fixed cost (a fixed category with a rule).
 * <ul>
 *   <li>Looked at: money out of the last {@link #MONTHS} months, not internal transfers, not rebuilt rows, not already
 *   in a fixed category or matched by the rule of one, not ignored.</li>
 *   <li>Grouped by account, currency and {@link #key}: the description without numbers, punctuation, month names and
 *   a few filler words, its first {@link #KEY_WORDS} words.</li>
 *   <li>A group is a recurring payment when its dates have a cadence ({@link FixedCosts#cadence}: monthly, every two
 *   months, quarterly, half-yearly, yearly), it has not stopped (the last payment is less than two cadences ago) and
 *   at least 70% of its amounts are within 40% of the median (bills that vary are fine, one-off big ones are not).</li>
 *   <li>The text offered for the rule is the longest piece every description of the group has, cut at whole words.</li>
 * </ul>
 */
@Service
public class RecurringPayments {

  public static final int MONTHS = 24;
  static final int KEY_WORDS = 5;
  static final int MAX_SUGGESTIONS = 40;
  static final int LAST_DATES = 3;
  private static final Set<String> FILLER = new HashSet<>(Arrays.asList(
      "gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre",
      "novembre", "dicembre", "january", "february", "march", "april", "may", "june", "july", "august", "september",
      "october", "november", "december", "gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov",
      "dic", "jan", "jun", "jul", "aug", "sep", "oct", "dec", "del", "della", "dei", "per", "con", "the", "and", "via",
      "rif", "ref", "num", "data", "ore"));

  /**
   * A recurring payment not yet among the fixed costs: {@code key} (with {@code account}) identifies it for "ignore";
   * {@code pattern} is the text for the rule; amounts are money out, positive.
   */
  public record Suggestion(String key, String name, String pattern, String account, String accountId, String currency,
                           FixedCosts.Cadence cadence, BigDecimal average, BigDecimal last, List<LocalDate> lastDates,
                           int payments) {
  }

  public record IgnoreRequest(String key, String accountId) {
  }

  /**
   * Turn into a fixed cost: into the fixed category {@code categoryId}, or a new one named {@code name} (an existing
   * category with that name is reused and marked fixed); a rule {@code pattern} for money out, of {@code accountId}
   * only when given; {@code cadence} only for a cost added from one movement (null: read from the payments).
   */
  public record AcceptRequest(String name, Long categoryId, String pattern, String accountId,
                              FixedCosts.Cadence cadence) {
  }

  public record Accepted(long categoryId, String category, long ruleId, int categorized) {
  }

  private final EntityManager em;
  private final CategoryRepository categories;
  private final CategoryRuleRepository rules;

  public RecurringPayments(EntityManager em, CategoryRepository categories, CategoryRuleRepository rules) {
    this.em = em;
    this.categories = categories;
    this.rules = rules;
  }

  @Transactional(readOnly = true)
  public List<Suggestion> suggestions(LocalDate today) {
    Set<Long> fixed = categories.findAll().stream().filter(Category::isFixed).map(Category::getId)
        .collect(Collectors.toSet());
    // a payment one of these rules matches is a fixed cost already, even when it kept another category (by hand)
    List<CategoryRule> fixedRules = rules.findAll().stream().filter(r -> fixed.contains(r.getCategoryId())).toList();
    Set<String> ignored = new HashSet<>();
    for (Object[] row : em.createQuery("SELECT i.key, i.account FROM FixedCostIgnored i", Object[].class)
        .getResultList()) {
      ignored.add(row[0] + "\n" + row[1]);
    }
    List<BankTransaction> rows = em.createQuery("SELECT t FROM BankTransaction t WHERE t.amount < 0 "
            + "AND t.internalTransfer = false AND t.datetime >= :from ORDER BY t.datetime", BankTransaction.class)
        .setParameter("from", Timestamp.valueOf(today.minusMonths(MONTHS).atStartOfDay())).getResultList();
    List<Payment> payments = new ArrayList<>();
    for (BankTransaction t : rows) {
      if (t.getSource() == BankTransaction.Source.DERIVED || (t.getCategoryId() != null && fixed.contains(t.getCategoryId()))
          || Rules.first(fixedRules, t) != null) {
        continue;
      }
      String key = key(t.getDescription());
      if (key.isEmpty() || ignored.contains(key + "\n" + t.getAccount())) {
        continue;
      }
      payments.add(new Payment(key, t.getAccount(), t.getCurrency() == null ? FixedCosts.EURO : t.getCurrency(),
          t.getDatetime().toLocalDateTime().toLocalDate(), t.getAmount().negate(), t.getDescription()));
    }
    return suggest(today, payments);
  }

  /** one payment, money out positive */
  record Payment(String key, String account, String currency, LocalDate day, BigDecimal amount, String description) {
  }

  /** the suggestions from the payments, without the database: see the class comment */
  static List<Suggestion> suggest(LocalDate today, List<Payment> payments) {
    Map<List<String>, List<Payment>> groups = new LinkedHashMap<>();
    for (Payment p : payments) {
      groups.computeIfAbsent(List.of(p.key(), p.account(), p.currency()), k -> new ArrayList<>()).add(p);
    }
    List<Suggestion> result = new ArrayList<>();
    for (List<Payment> group : groups.values()) {
      TreeMap<LocalDate, BigDecimal> byDay = new TreeMap<>();
      group.forEach(p -> byDay.merge(p.day(), p.amount(), BigDecimal::add));
      List<LocalDate> days = new ArrayList<>(byDay.keySet());
      FixedCosts.Cadence cadence = FixedCosts.cadence(days);
      if (cadence == FixedCosts.Cadence.UNKNOWN) {
        continue;
      }
      LocalDate last = days.getLast();
      if (!today.isBefore(last.plusMonths(2L * cadence.months))) {
        continue; // stopped
      }
      List<BigDecimal> amounts = new ArrayList<>(byDay.values());
      BigDecimal median = FixedCosts.median(amounts);
      if (median == null || median.signum() <= 0) {
        continue;
      }
      BigDecimal low = median.multiply(new BigDecimal("0.6"));
      BigDecimal high = median.multiply(new BigDecimal("1.4"));
      long similar = amounts.stream().filter(a -> a.compareTo(low) >= 0 && a.compareTo(high) <= 0).count();
      if (similar * 10 < amounts.size() * 7L) {
        continue;
      }
      String pattern = pattern(group.stream().map(Payment::description).toList(), group.getFirst().key());
      if (pattern == null) {
        continue;
      }
      List<BigDecimal> recent = amounts.subList(Math.max(0, amounts.size() - FixedCosts.LAST_PAYMENTS), amounts.size());
      BigDecimal average = recent.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
          .divide(BigDecimal.valueOf(recent.size()), 2, RoundingMode.HALF_UP);
      Payment any = group.getFirst();
      result.add(new Suggestion(any.key(), name(pattern), pattern, any.account(), AccountPages.idOf(any.account()),
          any.currency(), cadence, average, byDay.lastEntry().getValue().setScale(2, RoundingMode.HALF_UP),
          days.subList(Math.max(0, days.size() - LAST_DATES), days.size()).reversed(), days.size()));
    }
    result.sort(Comparator.comparing((Suggestion s) -> s.cadence().ordinal())
        .thenComparing(Suggestion::average, Comparator.reverseOrder()).thenComparing(Suggestion::name));
    return result.size() > MAX_SUGGESTIONS ? result.subList(0, MAX_SUGGESTIONS) : result;
  }

  /** the description without numbers, punctuation, month names and filler words: its first {@link #KEY_WORDS} words */
  static String key(String description) {
    if (description == null) {
      return "";
    }
    String text = description.toLowerCase(Locale.ROOT).replaceAll("[0-9]", " ").replaceAll("[^\\p{L} ]", " ");
    List<String> words = Arrays.stream(text.trim().split("\\s+"))
        .filter(w -> w.length() >= 3 && !FILLER.contains(w)).limit(KEY_WORDS).toList();
    String key = String.join(" ", words);
    return key.length() > 120 ? key.substring(0, 120) : key;
  }

  /**
   * The text for the rule: the longest piece that every description has (as the rules compare: lower case, spaces in
   * a row as one), cut to whole words, without numbers at its ends, at least 4 characters; else the first word of the
   * key if every description has it; null if nothing fits.
   */
  static String pattern(List<String> descriptions, String key) {
    List<String> texts = descriptions.stream().map(Rules::normalize).distinct().toList();
    String common = texts.getFirst();
    for (String t : texts.subList(1, texts.size())) {
      common = longestCommon(common, t);
      if (common.isEmpty()) {
        break;
      }
    }
    String cut = wholeWords(common, texts);
    if (cut != null && cut.length() >= 4) {
      return cut.length() > 100 ? cut.substring(0, 100).strip() : cut;
    }
    String first = key.split(" ")[0];
    return first.length() >= 4 && texts.stream().allMatch(t -> t.contains(first)) ? first : null;
  }

  /** {@code piece} without the partial words at its ends (a word is partial when a letter goes on in some text) */
  private static String wholeWords(String piece, List<String> texts) {
    String p = piece.strip();
    while (!p.isEmpty()) {
      String current = p;
      boolean startOk = texts.stream().allMatch(t -> {
        int i = t.indexOf(current);
        return i == 0 || !Character.isLetterOrDigit(t.charAt(i - 1));
      });
      boolean endOk = texts.stream().allMatch(t -> {
        int i = t.indexOf(current) + current.length();
        return i >= t.length() || !Character.isLetterOrDigit(t.charAt(i));
      });
      if (startOk && endOk) {
        break;
      }
      if (!startOk) {
        int space = p.indexOf(' ');
        p = space < 0 ? "" : p.substring(space + 1);
      }
      if (!endOk && !p.isEmpty()) {
        int space = p.lastIndexOf(' ');
        p = space < 0 ? "" : p.substring(0, space);
      }
      p = p.strip();
    }
    p = p.replaceAll("^[0-9\\W]+|[0-9\\W]+$", "").strip();
    return p.isEmpty() ? null : p;
  }

  static String longestCommon(String a, String b) {
    int[][] len = new int[a.length() + 1][b.length() + 1];
    int best = 0;
    int end = 0;
    for (int i = 1; i <= a.length(); i++) {
      for (int j = 1; j <= b.length(); j++) {
        if (a.charAt(i - 1) == b.charAt(j - 1)) {
          len[i][j] = len[i - 1][j - 1] + 1;
          if (len[i][j] > best) {
            best = len[i][j];
            end = i;
          }
        }
      }
    }
    return a.substring(end - best, end);
  }

  /** "enel energia" -> "Enel Energia", at most 60 characters */
  static String name(String pattern) {
    String n = Arrays.stream(pattern.split(" ")).filter(w -> !w.isEmpty())
        .map(w -> Character.toUpperCase(w.charAt(0)) + w.substring(1)).collect(Collectors.joining(" "));
    return n.length() > 60 ? n.substring(0, 60).strip() : n;
  }

  // --- ignore and accept --------------------------------------------------------------------------------------

  @Transactional
  public void ignore(IgnoreRequest request) {
    String key = request == null || request.key() == null ? "" : request.key().strip();
    String account = accountOf(request == null ? null : request.accountId());
    if (key.isEmpty() || key.length() > 120 || account == null) {
      throw Checks.bad("BAD_SUGGESTION");
    }
    boolean there = !em.createQuery("SELECT i.id FROM FixedCostIgnored i WHERE i.key = :k AND i.account = :a", Long.class)
        .setParameter("k", key).setParameter("a", account).getResultList().isEmpty();
    if (!there) {
      FixedCostIgnored i = new FixedCostIgnored();
      i.setKey(key);
      i.setAccount(account);
      i.setCreatedAt(Instant.now());
      em.persist(i);
    }
  }

  /** the ignored suggestions back (all of them) */
  @Transactional
  public int unignoreAll() {
    return em.createQuery("DELETE FROM FixedCostIgnored i").executeUpdate();
  }

  @Transactional
  public Accepted accept(AcceptRequest request) {
    if (request == null) {
      throw Checks.bad("BAD_BODY");
    }
    String pattern = Rules.normalize(request.pattern());
    if (pattern.length() < 2 || pattern.length() > 100) {
      throw Checks.bad("PATTERN_INVALID");
    }
    String account = null;
    if (request.accountId() != null && !request.accountId().isBlank()) {
      account = accountOf(request.accountId());
      if (account == null) {
        throw Checks.bad("ACCOUNT_NOT_FOUND");
      }
    }
    if (request.cadence() == FixedCosts.Cadence.UNKNOWN) {
      throw Checks.bad("CADENCE_INVALID");
    }
    Category category;
    if (request.categoryId() != null) {
      category = categories.findById(request.categoryId()).orElseThrow(NoSuchElementException::new);
    } else {
      String name = request.name() == null ? "" : request.name().strip();
      if (name.isEmpty() || name.length() > 60) {
        throw Checks.bad("NAME_INVALID");
      }
      category = categories.findAll().stream().filter(c -> c.getName().equalsIgnoreCase(name)).findFirst()
          .orElseGet(() -> {
            if (categories.count() >= Categories.MAX_CATEGORIES) {
              throw Checks.bad("TOO_MANY");
            }
            Category c = new Category();
            c.setName(name);
            return c;
          });
    }
    category.setFixed(true);
    categories.saveAndFlush(category);
    if (rules.count() >= Categories.MAX_RULES) {
      throw Checks.bad("TOO_MANY");
    }
    CategoryRule rule = new CategoryRule();
    rule.setCategoryId(category.getId());
    rule.setPattern(pattern);
    rule.setDirection(Rules.OUT);
    rule.setAccount(account);
    rule.setCadence(request.cadence() == null ? null : request.cadence().name());
    rules.saveAndFlush(rule);
    // the movements where this rule is the first that matches (the most precise, as "apply the rules" decides) get
    // its category, also when an older, less precise rule had given them another one; a category chosen by hand stays
    List<CategoryRule> ordered = Rules.ordered(rules.findAll());
    List<BankTransaction> rows = em.createQuery("SELECT t FROM BankTransaction t WHERE (t.categorySource IS NULL "
        + "OR t.categorySource <> :manual) AND t.internalTransfer = false AND t.source <> :derived", BankTransaction.class)
        .setParameter("manual", BankTransaction.CategorySource.MANUAL)
        .setParameter("derived", BankTransaction.Source.DERIVED).getResultList();
    int categorized = 0;
    for (BankTransaction t : rows) {
      CategoryRule first = Rules.first(ordered, t);
      if (first != null && first.getId().equals(rule.getId()) && !category.getId().equals(t.getCategoryId())) {
        t.setCategoryId(category.getId());
        t.setCategorySource(BankTransaction.CategorySource.RULE);
        categorized++;
      }
    }
    return new Accepted(category.getId(), category.getName(), rule.getId(), categorized);
  }

  /** the money account with this page id, null if none */
  private String accountOf(String accountId) {
    if (accountId == null) {
      return null;
    }
    for (String a : em.createQuery("SELECT DISTINCT t.account FROM BankTransaction t", String.class).getResultList()) {
      if (AccountPages.idOf(a).equals(accountId)) {
        return a;
      }
    }
    return null;
  }

  static ApiError conflict(String code) {
    return new ApiError(HttpStatus.CONFLICT, code, code);
  }
}
