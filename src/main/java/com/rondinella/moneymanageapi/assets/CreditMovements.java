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
 * Texts are separated by "|", matched in any case. Rows of derived savings accounts are not counted.
 */
public final class CreditMovements {

  private CreditMovements() {
  }

  /** given and repaid by then; left = given - repaid */
  public record Sums(BigDecimal given, BigDecimal repaid) {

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
      NavigableMap<LocalDate, Sums> sums = new TreeMap<>();
      BigDecimal g = BigDecimal.ZERO;
      BigDecimal r = BigDecimal.ZERO;
      for (Map.Entry<LocalDate, BigDecimal[]> e : byDay.entrySet()) {
        g = g.add(e.getValue()[0]);
        r = r.add(e.getValue()[1]);
        sums.put(e.getKey(), new Sums(g, r));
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
