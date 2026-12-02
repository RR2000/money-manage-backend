package com.rondinella.moneymanageapi.taxes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The taxes on realised gains in Italy, as liabilities, without the database.
 * <ul>
 *   <li>Scope: sales from {@link #FIRST_YEAR} on, at a source in the DECLARATIVE regime ("regime dichiarativo": a
 *   foreign broker such as Degiro, crypto exchanges and wallets); in the ADMINISTERED one the broker withholds the tax
 *   and nothing is owed. A source without a setting is DECLARATIVE.</li>
 *   <li>One liability per tax year and category (SECURITIES, CRYPTO): the gains and losses of the sales of that year
 *   netted (a simplification: in Italy the gains of an ETF are "redditi di capitale" that losses cannot offset, and
 *   losses carried over from past years are not used), times the rate of the category in that year, when positive.</li>
 *   <li>Rates: securities {@link #SECURITIES_RATE}; crypto-assets {@link #CRYPTO_RATE_UNTIL_2025} up to 2025 and
 *   {@link #CRYPTO_RATE_FROM_2026} from 1 January 2026 (Legge 30 dicembre 2024, n. 207, art. 1, comma 24, on art. 5 of
 *   D.Lgs. 461/1997).</li>
 *   <li>Due: with the balance of the tax return, 30 June of the next year ({@link #dueDate}).</li>
 *   <li>Closed by the F24 payment: a movement out within {@link #WINDOW_MONTHS} months of the due date, of about the
 *   same amount ({@link #TOLERANCE_SHARE}, at least {@link #TOLERANCE_MIN} euro); one payment can close every
 *   liability due that day together. Or by hand: paid on a day, or kept open (no payment matched).</li>
 *   <li>Owed on a day: the tax on the net gain of the sales of that year up to that day, until it is paid.</li>
 * </ul>
 */
public final class TaxRules {

  private TaxRules() {
  }

  public enum Category {
    SECURITIES,
    CRYPTO
  }

  public enum Regime {
    DECLARATIVE,
    ADMINISTERED
  }

  /** where a liability is: the year is not over (ACCRUING), over and not paid (DUE), PAID */
  public enum State {
    ACCRUING,
    DUE,
    PAID
  }

  public static final int FIRST_YEAR = 2026;
  public static final BigDecimal SECURITIES_RATE = new BigDecimal("0.26");
  public static final BigDecimal CRYPTO_RATE_UNTIL_2025 = new BigDecimal("0.26");
  public static final BigDecimal CRYPTO_RATE_FROM_2026 = new BigDecimal("0.33");
  static final int CRYPTO_NEW_RATE_YEAR = 2026;
  static final int WINDOW_MONTHS = 2;
  static final BigDecimal TOLERANCE_SHARE = new BigDecimal("0.10");
  static final BigDecimal TOLERANCE_MIN = new BigDecimal("5");

  /** one sale: its realised gain (negative: a loss) in euro */
  public record Sale(LocalDate day, String source, Category category, BigDecimal gain) {
  }

  /** a movement out that can be the F24 payment; {@code amount} positive */
  public record Payment(long id, LocalDate day, BigDecimal amount, String description) {
  }

  /** a liability set by hand: paid on {@code paidOn}, or kept open when it is null */
  public record Manual(int year, Category category, LocalDate paidOn) {
  }

  /**
   * The tax of one year and category: {@code gains} and {@code losses} (negative) of the sales up to today, their
   * {@code net}, the {@code rate} and the {@code amount}; {@code manual}: set by hand; {@code paidOn},
   * {@code paymentId}, {@code paymentText}: the payment that closed it (no id when closed by hand).
   */
  public record Liability(int year, Category category, int sales, BigDecimal gains, BigDecimal losses, BigDecimal net,
                          BigDecimal rate, BigDecimal amount, LocalDate dueDate, State state, boolean manual,
                          LocalDate paidOn, Long paymentId, String paymentText) {

    public boolean open() {
      return state != State.PAID;
    }
  }

  /** the rate of a category on the gains realised in {@code year} */
  public static BigDecimal rate(Category category, int year) {
    if (category == Category.CRYPTO) {
      return year >= CRYPTO_NEW_RATE_YEAR ? CRYPTO_RATE_FROM_2026 : CRYPTO_RATE_UNTIL_2025;
    }
    return SECURITIES_RATE;
  }

  /** the day the tax on the gains of {@code year} is due: the balance of the tax return, 30 June of the next year */
  public static LocalDate dueDate(int year) {
    return LocalDate.of(year + 1, 6, 30);
  }

  /** the tax on a net gain: the rate of it when positive, else 0 */
  public static BigDecimal tax(BigDecimal net, BigDecimal rate) {
    return net.signum() > 0 ? money(net.multiply(rate)) : BigDecimal.ZERO.setScale(2);
  }

  /** a payment is about the amount: within {@link #TOLERANCE_SHARE} of it, at least {@link #TOLERANCE_MIN} euro */
  static boolean about(BigDecimal paid, BigDecimal amount) {
    BigDecimal tolerance = amount.multiply(TOLERANCE_SHARE).max(TOLERANCE_MIN);
    return paid.subtract(amount).abs().compareTo(tolerance) <= 0;
  }

  private record Key(int year, Category category) {
  }

  /** the liabilities of the sales, with what is owed on every day */
  public static final class Ledger {
    private final Map<Key, List<Sale>> byKey;
    private final Map<Key, LocalDate> paidOn = new TreeMap<>(KEYS);
    private final List<Liability> liabilities = new ArrayList<>();

    private Ledger(Map<Key, List<Sale>> byKey) {
      this.byKey = byKey;
    }

    public List<Liability> liabilities() {
      return liabilities;
    }

    public List<Liability> open() {
      return liabilities.stream().filter(Liability::open).toList();
    }

    /** what is owed on {@code day}: the tax on the sales of each year up to that day, until it is paid */
    public BigDecimal owedOn(LocalDate day) {
      BigDecimal sum = BigDecimal.ZERO;
      for (Map.Entry<Key, List<Sale>> e : byKey.entrySet()) {
        LocalDate paid = paidOn.get(e.getKey());
        if (paid != null && !day.isBefore(paid)) {
          continue;
        }
        sum = sum.add(tax(net(e.getValue(), day), rate(e.getKey().category(), e.getKey().year())));
      }
      return sum;
    }
  }

  private static final Comparator<Key> KEYS = Comparator.comparingInt(Key::year).thenComparing(Key::category);

  /**
   * The ledger of {@code today}: the sales in scope grouped by year and category, each liability closed by hand or by
   * its payment (only once its year is over).
   */
  public static Ledger ledger(List<Sale> sales, Map<String, Regime> regimes, List<Manual> manual,
                              List<Payment> payments, LocalDate today) {
    Map<Key, List<Sale>> byKey = new TreeMap<>(KEYS);
    for (Sale s : sales) {
      if (s.day().getYear() < FIRST_YEAR || s.day().isAfter(today) || s.gain() == null
          || regimes.getOrDefault(s.source(), Regime.DECLARATIVE) != Regime.DECLARATIVE) {
        continue;
      }
      byKey.computeIfAbsent(new Key(s.day().getYear(), s.category()), k -> new ArrayList<>()).add(s);
    }
    Ledger ledger = new Ledger(byKey);
    Map<Key, Manual> byHand = new LinkedHashMap<>();
    manual.forEach(m -> byHand.put(new Key(m.year(), m.category()), m));

    // the amount of each year up to today; the ones with nothing to pay are not liabilities
    Map<Key, BigDecimal> amounts = new LinkedHashMap<>();
    byKey.forEach((k, list) -> {
      BigDecimal amount = tax(net(list, today), rate(k.category(), k.year()));
      if (amount.signum() > 0) {
        amounts.put(k, amount);
      }
    });

    // the payments: by hand first, then one payment each, then one payment for all those due the same day
    Map<Key, Payment> paidBy = new LinkedHashMap<>();
    Set<Long> used = new HashSet<>();
    List<Key> toMatch = new ArrayList<>();
    for (Key k : amounts.keySet()) {
      Manual m = byHand.get(k);
      if (m != null) {
        if (m.paidOn() != null) {
          ledger.paidOn.put(k, m.paidOn());
        }
      } else if (k.year() < today.getYear()) {
        toMatch.add(k);
      }
    }
    for (Key k : List.copyOf(toMatch)) {
      Payment p = best(payments, used, dueDate(k.year()), amounts.get(k), today);
      if (p != null) {
        used.add(p.id());
        paidBy.put(k, p);
        toMatch.remove(k);
      }
    }
    Map<LocalDate, List<Key>> sameDay = new TreeMap<>();
    toMatch.forEach(k -> sameDay.computeIfAbsent(dueDate(k.year()), d -> new ArrayList<>()).add(k));
    sameDay.forEach((due, keys) -> {
      if (keys.size() < 2) {
        return;
      }
      BigDecimal total = keys.stream().map(amounts::get).reduce(BigDecimal.ZERO, BigDecimal::add);
      Payment p = best(payments, used, due, total, today);
      if (p != null) {
        used.add(p.id());
        keys.forEach(k -> paidBy.put(k, p));
      }
    });
    paidBy.forEach((k, p) -> ledger.paidOn.put(k, p.day()));

    amounts.forEach((k, amount) -> {
      List<Sale> list = byKey.get(k);
      BigDecimal gains = BigDecimal.ZERO;
      BigDecimal losses = BigDecimal.ZERO;
      for (Sale s : list) {
        if (s.gain().signum() > 0) {
          gains = gains.add(s.gain());
        } else {
          losses = losses.add(s.gain());
        }
      }
      LocalDate paid = ledger.paidOn.get(k);
      Payment p = paidBy.get(k);
      State state = paid != null && !paid.isAfter(today) ? State.PAID
          : k.year() < today.getYear() ? State.DUE : State.ACCRUING;
      ledger.liabilities.add(new Liability(k.year(), k.category(), list.size(), money(gains), money(losses),
          money(gains.add(losses)), rate(k.category(), k.year()), amount, dueDate(k.year()), state,
          byHand.containsKey(k), paid, p == null ? null : p.id(), p == null ? null : p.description()));
    });
    return ledger;
  }

  /** the payment of about {@code amount} closest to it (then to the due date), around the due date, not used yet */
  static Payment best(List<Payment> payments, Set<Long> used, LocalDate due, BigDecimal amount, LocalDate today) {
    LocalDate from = due.minusMonths(WINDOW_MONTHS);
    LocalDate to = due.plusMonths(WINDOW_MONTHS);
    return payments.stream()
        .filter(p -> !used.contains(p.id()) && !p.day().isBefore(from) && !p.day().isAfter(to)
            && !p.day().isAfter(today) && about(p.amount(), amount))
        .min(Comparator.comparing((Payment p) -> p.amount().subtract(amount).abs())
            .thenComparing(p -> Math.abs(p.day().toEpochDay() - due.toEpochDay()))
            .thenComparing(Payment::id))
        .orElse(null);
  }

  /** the net gain of the sales up to {@code day} */
  private static BigDecimal net(List<Sale> sales, LocalDate day) {
    BigDecimal net = BigDecimal.ZERO;
    for (Sale s : sales) {
      if (!s.day().isAfter(day)) {
        net = net.add(s.gain());
      }
    }
    return net;
  }

  /**
   * The latent tax of the securities, for information (it is not owed): the unrealised gain of each position at
   * {@link #SECURITIES_RATE}, only the positive ones (the losses of a fund do not offset the gains of another).
   */
  public static BigDecimal latentSecurities(List<BigDecimal> gains) {
    BigDecimal sum = BigDecimal.ZERO.setScale(2);
    for (BigDecimal g : gains) {
      sum = sum.add(tax(g, SECURITIES_RATE));
    }
    return sum;
  }

  /** the latent tax of the crypto: the unrealised gain of all of it together at the crypto rate of {@code year} */
  public static BigDecimal latentCrypto(BigDecimal unrealised, int year) {
    return tax(unrealised, rate(Category.CRYPTO, year));
  }

  static BigDecimal money(BigDecimal value) {
    return value.setScale(2, RoundingMode.HALF_UP);
  }
}
