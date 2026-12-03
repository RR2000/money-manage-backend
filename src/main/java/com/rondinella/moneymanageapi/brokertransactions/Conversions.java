package com.rondinella.moneymanageapi.brokertransactions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Corporate actions the broker writes as two executions: Degiro moves a holding to another product (a new name, a new
 * ISIN after a merger or a change of issuer, another line) with one row out and one row in, on the same day, with no
 * time, no order and no fee, worth the same. Such a pair is a conversion, not a sale and a purchase: the units and their
 * cost go from the old line to the new one; nothing is realised, nothing is taxed, no money moves.
 */
public final class Conversions {

  /** how far apart the two values may be, as a share of the larger (the broker rounds the prices) */
  static final BigDecimal TOLERANCE = new BigDecimal("0.01");

  /** one conversion: the row out of the old line and the row into the new one */
  public record Pair(BrokerTransaction out, BrokerTransaction in) {
  }

  private Conversions() {
  }

  /**
   * The conversions among the executions: each row in one pair at most; for a row out, the row in of the same ISIN
   * first, then the one with the same quantity, then the closest value.
   */
  public static List<Pair> find(List<BrokerTransaction> all) {
    List<BrokerTransaction> outs = all.stream().filter(t -> candidate(t) && t.getQuantity().signum() < 0)
        .sorted(Comparator.comparing(BrokerTransaction::getDatetime).thenComparing(BrokerTransaction::getId,
            Comparator.nullsLast(Comparator.naturalOrder())))
        .toList();
    List<BrokerTransaction> ins = all.stream().filter(t -> candidate(t) && t.getQuantity().signum() > 0).toList();
    Set<BrokerTransaction> used = new HashSet<>();
    List<Pair> pairs = new ArrayList<>();
    for (BrokerTransaction out : outs) {
      LocalDate day = day(out);
      BigDecimal value = value(out);
      BrokerTransaction best = ins.stream()
          .filter(in -> !used.contains(in) && day(in).equals(day) && close(value, value(in)))
          .min(Comparator.<BrokerTransaction>comparingInt(in -> in.getIsin().equals(out.getIsin()) ? 0 : 1)
              .thenComparingInt(in -> in.getQuantity().compareTo(out.getQuantity().negate()) == 0 ? 0 : 1)
              .thenComparing(in -> value(in).subtract(value).abs()))
          .orElse(null);
      if (best != null) {
        used.add(best);
        pairs.add(new Pair(out, best));
      }
    }
    return pairs;
  }

  /** a row that can be half of a conversion: no order, no fee, no time of the day, a quantity and a price */
  static boolean candidate(BrokerTransaction t) {
    return t.getDatetime() != null && t.getIsin() != null && t.getQuantity() != null && t.getQuantity().signum() != 0
        && t.getStockPrice() != null && (t.getOrderId() == null || t.getOrderId().isBlank())
        && (t.getFee() == null || t.getFee().signum() == 0)
        && t.getDatetime().toLocalDateTime().toLocalTime().equals(LocalTime.MIDNIGHT);
  }

  private static LocalDate day(BrokerTransaction t) {
    return t.getDatetime().toLocalDateTime().toLocalDate();
  }

  private static BigDecimal value(BrokerTransaction t) {
    return t.getQuantity().multiply(t.getStockPrice()).abs();
  }

  private static boolean close(BigDecimal a, BigDecimal b) {
    BigDecimal larger = a.max(b);
    return larger.signum() > 0
        && a.subtract(b).abs().divide(larger, 10, RoundingMode.HALF_UP).compareTo(TOLERANCE) <= 0;
  }
}
