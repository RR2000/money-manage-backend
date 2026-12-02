package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Holdings, values and gains of crypto from its movements and the prices, without the database.
 * <ul>
 *   <li>Units on a day: what came in (bought, deposited, rewarded) minus what went out (sold, withdrawn, paid as a fee)
 *   by then, by source and asset.</li>
 *   <li>Price on a day: the last stored price by then, else the last unit price of a movement; euro is worth 1. A
 *   movement without a value is worth its units at the price of its day.</li>
 *   <li>Cost: what came in cost (value and fees). A lot sold takes away its purchase value when the file says it
 *   (Revolut), else the average cost of the units (Binance); a withdrawal and a fee take away the average cost.</li>
 *   <li>A withdrawal and a deposit of the same asset at another source within {@link #TRANSFER_DAYS} days and about the
 *   same units ({@link #TRANSFER_SHARE}) are one transfer between the user's own accounts: the deposit keeps the cost of
 *   the units withdrawn, no gain.</li>
 *   <li>Realised gain: what a lot sold was worth less its cost; a fee is a loss of its cost. Income: the value of the
 *   rewards (staking, Learn &amp; Earn, Earn interest, airdrops) when received.</li>
 * </ul>
 */
public final class CryptoPortfolio {

  private CryptoPortfolio() {
  }

  public record Holding(String source, String asset, BigDecimal units, BigDecimal price, BigDecimal value,
                        BigDecimal cost, BigDecimal unrealised) {
  }

  public record Totals(BigDecimal value, BigDecimal cost, BigDecimal unrealised, BigDecimal realised, BigDecimal income) {
  }

  /** one lot sold (not euro itself): its realised gain in euro (negative: a loss) */
  public record Sale(String source, String asset, LocalDate day, BigDecimal gain) {
  }

  private static final BigDecimal DUST = new BigDecimal("0.00000001");
  static final int TRANSFER_DAYS = 5;
  static final BigDecimal TRANSFER_SHARE = new BigDecimal("0.02");
  public static final String EURO = "EUR";

  static boolean in(CryptoMovement.Kind k) {
    return k != CryptoMovement.Kind.SELL && k != CryptoMovement.Kind.WITHDRAWAL && k != CryptoMovement.Kind.FEE;
  }

  static boolean reward(CryptoMovement.Kind k) {
    return k == CryptoMovement.Kind.STAKING_REWARD || k == CryptoMovement.Kind.LEARN_REWARD
        || k == CryptoMovement.Kind.EARN_REWARD;
  }

  /** the prices of every asset by day: the stored ones, and the unit prices of the movements */
  static final class Pricer {
    private final Map<String, NavigableMap<LocalDate, BigDecimal>> stored;
    private final Map<String, NavigableMap<LocalDate, BigDecimal>> seen = new HashMap<>();

    Pricer(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> stored) {
      this.stored = stored;
      for (CryptoMovement m : movements) {
        if (m.getUnitPrice() != null && m.getUnitPrice().signum() > 0) {
          seen.computeIfAbsent(m.getAsset(), a -> new TreeMap<>()).put(m.getDay(), m.getUnitPrice());
        }
      }
    }

    BigDecimal on(String asset, LocalDate day) {
      if (EURO.equals(asset)) {
        return BigDecimal.ONE;
      }
      NavigableMap<LocalDate, BigDecimal> s = stored.get(asset);
      Map.Entry<LocalDate, BigDecimal> e = s == null ? null : s.floorEntry(day);
      if (e != null) {
        return e.getValue();
      }
      NavigableMap<LocalDate, BigDecimal> u = seen.get(asset);
      Map.Entry<LocalDate, BigDecimal> f = u == null ? null : u.floorEntry(day);
      if (f != null) {
        return f.getValue();
      }
      // before the first known price: the first one after
      Map.Entry<LocalDate, BigDecimal> g = s == null ? null : s.ceilingEntry(day);
      if (g == null && u != null) {
        g = u.ceilingEntry(day);
      }
      return g == null ? null : g.getValue();
    }

    /** the euro of a movement: its value, else its units at the price of its day (0 when no price is known) */
    BigDecimal value(CryptoMovement m) {
      if (m.getValue() != null) {
        return m.getValue();
      }
      BigDecimal p = on(m.getAsset(), m.getDay());
      return p == null ? BigDecimal.ZERO : m.getUnits().multiply(p);
    }
  }

  /** what the movements up to a day make: units and cost by source and asset, realised gain, income, the sales */
  record State(Map<String, BigDecimal> units, Map<String, BigDecimal> cost, BigDecimal realised, BigDecimal income,
               List<Sale> sales) {
  }

  static State walk(List<CryptoMovement> movements, Pricer pricer, LocalDate day) {
    Map<String, BigDecimal> units = new TreeMap<>();
    Map<String, BigDecimal> cost = new TreeMap<>();
    BigDecimal realised = BigDecimal.ZERO;
    BigDecimal income = BigDecimal.ZERO;
    Map<CryptoMovement, CryptoMovement> transfers = transfers(movements);
    Map<CryptoMovement, BigDecimal> withdrawnCost = new java.util.IdentityHashMap<>();
    List<Sale> sales = new ArrayList<>();
    for (CryptoMovement m : sorted(movements, transfers)) {
      if (m.getDay().isAfter(day)) {
        break;
      }
      String k = m.getSource() + "|" + m.getAsset();
      BigDecimal u = units.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal c = cost.getOrDefault(k, BigDecimal.ZERO);
      CryptoMovement.Kind kind = m.getKind();
      if (in(kind)) {
        BigDecimal value = pricer.value(m);
        CryptoMovement from = transfers.get(m);
        if (from != null && withdrawnCost.containsKey(from)) {
          value = withdrawnCost.get(from);
        }
        if (reward(kind)) {
          income = income.add(value);
        }
        units.put(k, u.add(m.getUnits()));
        cost.put(k, c.add(value).add(nz(m.getFee())));
        continue;
      }
      BigDecimal share = u.signum() <= 0 ? BigDecimal.ONE : m.getUnits().divide(u, 12, RoundingMode.HALF_UP).min(BigDecimal.ONE);
      BigDecimal out = kind == CryptoMovement.Kind.SELL && m.getPurchaseValue() != null ? m.getPurchaseValue()
          : c.multiply(share);
      units.put(k, u.subtract(m.getUnits()));
      cost.put(k, c.subtract(out).max(BigDecimal.ZERO));
      if (kind == CryptoMovement.Kind.SELL) {
        realised = realised.add(pricer.value(m)).subtract(out);
        if (!EURO.equals(m.getAsset())) {
          sales.add(new Sale(m.getSource(), m.getAsset(), m.getDay(),
              pricer.value(m).subtract(out).setScale(2, RoundingMode.HALF_UP)));
        }
      } else if (kind == CryptoMovement.Kind.FEE) {
        realised = realised.subtract(out);
      } else {
        withdrawnCost.put(m, out);
      }
    }
    return new State(units, cost, realised, income, sales);
  }

  /**
   * The transfers between the user's own accounts: each deposit with the withdrawal it comes from (same asset, another
   * source, the same day or a few days before, about the same units), each withdrawal used once.
   */
  static Map<CryptoMovement, CryptoMovement> transfers(List<CryptoMovement> movements) {
    Map<CryptoMovement, CryptoMovement> out = new java.util.IdentityHashMap<>();
    List<CryptoMovement> withdrawals = new ArrayList<>(movements.stream()
        .filter(m -> m.getKind() == CryptoMovement.Kind.WITHDRAWAL).sorted(Comparator.comparing(CryptoMovement::getDay))
        .toList());
    movements.stream().filter(m -> m.getKind() == CryptoMovement.Kind.DEPOSIT)
        .sorted(Comparator.comparing(CryptoMovement::getDay)).forEach(d -> {
          for (CryptoMovement w : withdrawals) {
            long days = ChronoUnit.DAYS.between(w.getDay(), d.getDay());
            if (w.getAsset().equals(d.getAsset()) && !w.getSource().equals(d.getSource()) && days >= 0
                && days <= TRANSFER_DAYS
                && w.getUnits().subtract(d.getUnits()).abs().compareTo(w.getUnits().multiply(TRANSFER_SHARE)) <= 0) {
              out.put(d, w);
              withdrawals.remove(w);
              return;
            }
          }
        });
    return out;
  }

  /** the holdings of {@code day}, by source and asset, the ones with units only; largest value first */
  public static List<Holding> holdings(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                       LocalDate day) {
    return holdings(movements, new Pricer(movements, prices), day);
  }

  static List<Holding> holdings(List<CryptoMovement> movements, Pricer pricer, LocalDate day) {
    State s = walk(movements, pricer, day);
    List<Holding> out = new ArrayList<>();
    s.units().forEach((k, u) -> {
      if (u.abs().compareTo(DUST) < 0) {
        return;
      }
      String[] parts = k.split("\\|", 2);
      BigDecimal price = pricer.on(parts[1], day);
      BigDecimal value = price == null ? null : u.multiply(price).setScale(2, RoundingMode.HALF_UP);
      BigDecimal c = s.cost().get(k).setScale(2, RoundingMode.HALF_UP);
      out.add(new Holding(parts[0], parts[1], u.stripTrailingZeros(), price, value, c,
          value == null ? null : value.subtract(c)));
    });
    out.sort(Comparator.comparing((Holding h) -> h.value() == null ? BigDecimal.ZERO : h.value()).reversed());
    return out;
  }

  public static Totals totals(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                              List<Holding> holdings, LocalDate day) {
    BigDecimal value = BigDecimal.ZERO;
    BigDecimal cost = BigDecimal.ZERO;
    for (Holding h : holdings) {
      value = value.add(nz(h.value()));
      cost = cost.add(h.cost());
    }
    State s = walk(movements, new Pricer(movements, prices), day);
    return new Totals(value, cost, value.subtract(cost), s.realised().setScale(2, RoundingMode.HALF_UP),
        s.income().setScale(2, RoundingMode.HALF_UP));
  }

  /** every lot sold up to {@code day} (not euro itself), oldest first */
  public static List<Sale> sales(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                 LocalDate day) {
    return walk(movements, new Pricer(movements, prices), day).sales();
  }

  /** the value of every holding on {@code day} together (0 when there is none) */
  public static BigDecimal valueOn(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                   LocalDate day) {
    return valueOn(movements, new Pricer(movements, prices), day);
  }

  static BigDecimal valueOn(List<CryptoMovement> movements, Pricer pricer, LocalDate day) {
    BigDecimal sum = BigDecimal.ZERO;
    for (Holding h : holdings(movements, pricer, day)) {
      sum = sum.add(nz(h.value()));
    }
    return sum;
  }

  private static List<CryptoMovement> sorted(List<CryptoMovement> movements, Map<CryptoMovement, CryptoMovement> transfers) {
    List<CryptoMovement> list = new ArrayList<>(movements);
    // on the same day what comes in before what goes out; the deposit of a transfer after its withdrawal
    list.sort(Comparator.comparing(CryptoMovement::getDay)
        .thenComparing(m -> transfers.containsKey(m) ? 2 : in(m.getKind()) ? 0 : 1));
    return list;
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }
}
