package com.rondinella.moneymanageapi.assets;

import com.rondinella.moneymanageapi.banktransactions.BankTransaction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * A credit (money lent) that follows the movements: what was given (money out whose description has one of the
 * "given" texts) less what came back (movements with one of the "repaid" texts: money in lowers the credit, money out,
 * e.g. an overpayment returned, raises it). Its value on a day is the sum by then; before the first movement it is 0.
 * Texts are separated by "|", matched in any case. Rows of derived savings accounts are not counted. When the credit
 * also follows a debt with a plan (money borrowed and lent on), what comes back pays that plan's instalments for the
 * borrower: only their principal lowers the credit, their interest is "interest covered" (Schedule.principalIn).
 */
public final class CreditMovements {

  private CreditMovements() {
  }

  /** given and repaid (principal) by then, and the interest covered by what came back; left = given - repaid */
  public record Sums(BigDecimal given, BigDecimal repaid, BigDecimal interest) {

    public Sums(BigDecimal given, BigDecimal repaid) {
      this(given, repaid, BigDecimal.ZERO);
    }

    public BigDecimal left() {
      return given.subtract(repaid);
    }
  }

  static List<String> texts(String joined) {
    List<String> out = new ArrayList<>();
    if (joined != null) {
      for (String t : joined.split("\\|")) {
        String s = t.strip().toLowerCase(Locale.ROOT);
        if (!s.isEmpty()) {
          out.add(s);
        }
      }
    }
    return out;
  }

  public static boolean follows(OtherAsset a) {
    return !texts(a.getGivenText()).isEmpty();
  }

  /** for each credit that follows movements: its sums after every day with a movement */
  public static Map<Long, NavigableMap<LocalDate, Sums>> of(List<OtherAsset> assets, List<BankTransaction> movements) {
    return of(assets, movements, Map.of());
  }

  public static Map<Long, NavigableMap<LocalDate, Sums>> of(List<OtherAsset> assets, List<BankTransaction> movements,
                                                            Map<Long, Debt> debts) {
    Map<Long, NavigableMap<LocalDate, Sums>> out = new HashMap<>();
    for (OtherAsset a : assets) {
      if (!follows(a)) {
        continue;
      }
      List<String> given = texts(a.getGivenText());
      List<String> repaid = texts(a.getRepaidText());
      NavigableMap<LocalDate, BigDecimal[]> byDay = new TreeMap<>();
      for (BankTransaction t : movements) {
        if (t.getSource() == BankTransaction.Source.DERIVED || t.getAmount() == null || t.getDatetime() == null
            || t.getDescription() == null) {
          continue;
        }
        String d = t.getDescription().toLowerCase(Locale.ROOT);
        LocalDate day = t.getDatetime().toLocalDateTime().toLocalDate();
        if (t.getAmount().signum() < 0 && given.stream().anyMatch(d::contains)) {
          byDay.computeIfAbsent(day, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO})[0] =
              byDay.get(day)[0].add(t.getAmount().negate());
        } else if (repaid.stream().anyMatch(d::contains)) {
          byDay.computeIfAbsent(day, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO})[1] =
              byDay.get(day)[1].add(t.getAmount());
        }
      }
      Debt plan = a.getFollowsDebtId() == null ? null : debts.get(a.getFollowsDebtId());
      NavigableMap<LocalDate, Sums> sums = new TreeMap<>();
      BigDecimal g = BigDecimal.ZERO;
      BigDecimal r = BigDecimal.ZERO;
      // with a plan the principal due grows on the days of the instalments too, not only on days with movements
      java.util.SortedSet<LocalDate> days = new java.util.TreeSet<>(byDay.keySet());
      if (plan != null && Schedule.planned(plan)) {
        for (int k = 0; k < plan.getPayments(); k++) {
          days.add(plan.getFirstPayment().plusMonths(k));
        }
      }
      for (LocalDate day : days) {
        BigDecimal[] v = byDay.get(day);
        if (v != null) {
          g = g.add(v[0]);
          r = r.add(v[1]);
        }
        if (plan != null && Schedule.planned(plan)) {
          BigDecimal principal = Schedule.principalIn(plan, r, day);
          sums.put(day, new Sums(g, principal, r.subtract(principal)));
        } else {
          sums.put(day, new Sums(g, r));
        }
      }
      out.put(a.getId(), sums);
    }
    return out;
  }

  /** the sums of a credit on {@code day}: zero before its first movement */
  public static Sums on(NavigableMap<LocalDate, Sums> sums, LocalDate day) {
    Map.Entry<LocalDate, Sums> e = sums == null ? null : sums.floorEntry(day);
    return e == null ? new Sums(BigDecimal.ZERO, BigDecimal.ZERO) : e.getValue();
  }
}
