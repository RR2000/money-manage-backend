package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Holdings, values and gains of crypto from its movements and the prices, without the database. Units on a day: what
 * came in (bought, deposited, rewarded) minus what went out (sold, withdrawn) by then. Price on a day: the last price
 * known by then (stored prices first, else the last unit price of a movement). Cost: what came in cost (value and
 * fees) less the cost of the lots sold and, for a withdrawal, the average cost of the units withdrawn. Realised gain:
 * value of the lots sold less their cost. Income: the value of the rewards when received.
 */
public final class CryptoPortfolio {

  private CryptoPortfolio() {
  }

  public record Holding(String source, String asset, BigDecimal units, BigDecimal price, BigDecimal value,
                        BigDecimal cost, BigDecimal unrealised) {
  }

  public record Totals(BigDecimal value, BigDecimal cost, BigDecimal unrealised, BigDecimal realised, BigDecimal income) {
  }

  private static final BigDecimal DUST = new BigDecimal("0.00000001");

  static boolean in(CryptoMovement.Kind k) {
    return k != CryptoMovement.Kind.SELL && k != CryptoMovement.Kind.WITHDRAWAL;
  }

  /** the holdings of {@code day}, by source and asset, the ones with units only; largest value first */
  public static List<Holding> holdings(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                       LocalDate day) {
    Map<String, BigDecimal> units = new TreeMap<>();
    Map<String, BigDecimal> cost = new TreeMap<>();
    for (CryptoMovement m : sorted(movements)) {
      if (m.getDay().isAfter(day)) {
        continue;
      }
      String k = m.getSource() + "|" + m.getAsset();
      BigDecimal u = units.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal c = cost.getOrDefault(k, BigDecimal.ZERO);
      if (in(m.getKind())) {
        units.put(k, u.add(m.getUnits()));
        cost.put(k, c.add(nz(m.getValue())).add(nz(m.getFee())));
      } else if (m.getKind() == CryptoMovement.Kind.SELL) {
        units.put(k, u.subtract(m.getUnits()));
        cost.put(k, c.subtract(nz(m.getPurchaseValue())).max(BigDecimal.ZERO));
      } else {
        BigDecimal share = u.signum() <= 0 ? BigDecimal.ONE : m.getUnits().divide(u, 12, RoundingMode.HALF_UP).min(BigDecimal.ONE);
        units.put(k, u.subtract(m.getUnits()));
        cost.put(k, c.subtract(c.multiply(share)).max(BigDecimal.ZERO));
      }
    }
    List<Holding> out = new ArrayList<>();
    units.forEach((k, u) -> {
      if (u.abs().compareTo(DUST) < 0) {
        return;
      }
      String[] parts = k.split("\\|", 2);
      BigDecimal price = price(parts[1], movements, prices, day);
      BigDecimal value = price == null ? null : u.multiply(price).setScale(2, RoundingMode.HALF_UP);
      BigDecimal c = cost.get(k).setScale(2, RoundingMode.HALF_UP);
      out.add(new Holding(parts[0], parts[1], u.stripTrailingZeros(), price, value, c,
          value == null ? null : value.subtract(c)));
    });
    out.sort(Comparator.comparing((Holding h) -> h.value() == null ? BigDecimal.ZERO : h.value()).reversed());
    return out;
  }

  public static Totals totals(List<CryptoMovement> movements, List<Holding> holdings, LocalDate day) {
    BigDecimal value = BigDecimal.ZERO;
    BigDecimal cost = BigDecimal.ZERO;
    for (Holding h : holdings) {
      value = value.add(nz(h.value()));
      cost = cost.add(h.cost());
    }
    BigDecimal realised = BigDecimal.ZERO;
    BigDecimal income = BigDecimal.ZERO;
    for (CryptoMovement m : movements) {
      if (m.getDay().isAfter(day)) {
        continue;
      }
      if (m.getKind() == CryptoMovement.Kind.SELL) {
        realised = realised.add(nz(m.getValue()).subtract(nz(m.getPurchaseValue())));
      } else if (m.getKind() == CryptoMovement.Kind.STAKING_REWARD || m.getKind() == CryptoMovement.Kind.LEARN_REWARD) {
        income = income.add(nz(m.getValue()));
      }
    }
    return new Totals(value, cost, value.subtract(cost), realised.setScale(2, RoundingMode.HALF_UP),
        income.setScale(2, RoundingMode.HALF_UP));
  }

  /** the value of every holding on {@code day} together (0 when there is none) */
  public static BigDecimal valueOn(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                   LocalDate day) {
    BigDecimal sum = BigDecimal.ZERO;
    for (Holding h : holdings(movements, prices, day)) {
      sum = sum.add(nz(h.value()));
    }
    return sum;
  }

  /** the price of a unit on {@code day}: the last stored one by then, else the last unit price of a movement */
  static BigDecimal price(String asset, List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                          LocalDate day) {
    NavigableMap<LocalDate, BigDecimal> stored = prices.get(asset);
    Map.Entry<LocalDate, BigDecimal> e = stored == null ? null : stored.floorEntry(day);
    if (e != null) {
      return e.getValue();
    }
    NavigableMap<LocalDate, BigDecimal> seen = new TreeMap<>();
    for (CryptoMovement m : movements) {
      if (m.getAsset().equals(asset) && m.getUnitPrice() != null && m.getUnitPrice().signum() > 0) {
        seen.put(m.getDay(), m.getUnitPrice());
      }
    }
    Map.Entry<LocalDate, BigDecimal> s = seen.floorEntry(day);
    return s == null ? null : s.getValue();
  }

  private static List<CryptoMovement> sorted(List<CryptoMovement> movements) {
    List<CryptoMovement> list = new ArrayList<>(movements);
    // on the same day what comes in before what goes out
    list.sort(Comparator.comparing(CryptoMovement::getDay).thenComparing(m -> in(m.getKind()) ? 0 : 1));
    return list;
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }
}
