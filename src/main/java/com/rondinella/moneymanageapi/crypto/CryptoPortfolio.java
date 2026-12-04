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
    Map<CryptoMovement, CryptoMovement> transfers = transfers(movements);
    return walk(pricer, transfers, sorted(movements, transfers), day);
  }

  /** the same walk on movements already paired ({@code transfers}) and put in order ({@code order}) */
  private static State walk(Pricer pricer, Map<CryptoMovement, CryptoMovement> transfers, List<CryptoMovement> order,
                            LocalDate day) {
    return new Walker(pricer, transfers, order).advance(day);
  }

  /**
   * The walk, one movement after the other in {@code order}, that can go on to a later day: up to a day it takes the
   * movements before the first one dated after that day, so up to a later day it takes the same ones and then more. Going
   * on from where it stopped is the same as walking again from the start.
   */
  private static final class Walker {
    private final Pricer pricer;
    private final Map<CryptoMovement, CryptoMovement> transfers;
    private final List<CryptoMovement> order;
    private final Map<String, BigDecimal> units = new TreeMap<>();
    private final Map<String, BigDecimal> cost = new TreeMap<>();
    private final Map<CryptoMovement, BigDecimal> withdrawnCost = new java.util.IdentityHashMap<>();
    private final List<Sale> sales = new ArrayList<>();
    private BigDecimal realised = BigDecimal.ZERO;
    private BigDecimal income = BigDecimal.ZERO;
    private int next;

    Walker(Pricer pricer, Map<CryptoMovement, CryptoMovement> transfers, List<CryptoMovement> order) {
      this.pricer = pricer;
      this.transfers = transfers;
      this.order = order;
    }

    /**
     * on to {@code day} (not before the day of the last call); the state shares its maps with the walker: read it before
     * going on
     */
    State advance(LocalDate day) {
      while (next < order.size() && !order.get(next).getDay().isAfter(day)) {
        step(order.get(next));
        next++;
      }
      return new State(units, cost, realised, income, sales);
    }

    private void step(CryptoMovement m) {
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
        return;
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
  }

  /**
   * one account (source) up to a day: what came in from outside (euro deposits, crypto deposits that are no transfer
   * from another of the user's accounts, purchases paid from outside such as Revolut's) and went out to outside (euro
   * withdrawals, crypto withdrawals to no account of the user, sales paid out such as Revolut's), in euro of their day;
   * what moved between the user's accounts (in at the cost it carries, out at its value of the day); value and cost
   * held, realised gain (sales and swaps; fees are a loss), income; DeFi ({@link DefiPositions}): the cost put into
   * positions, the value that came back from them, the gain of the positions closed (apart from the realised gain of
   * sales and swaps)
   */
  public record Account(String source, BigDecimal inOutside, BigDecimal outOutside, BigDecimal inFromOwn,
                        BigDecimal outToOwn, BigDecimal value, BigDecimal cost, BigDecimal unrealised,
                        BigDecimal realised, BigDecimal income, BigDecimal defiIn, BigDecimal defiOut,
                        BigDecimal defiRealised) {
  }

  /** every account up to {@code day} and, last, all of them together (source "ALL": the moves between them cancel) */
  public static List<Account> accounts(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                       LocalDate day) {
    return walk(movements, prices, day).accounts();
  }

  /** the DeFi positions up to {@code day}, with their cost, what came back and their gain when closed */
  public static List<DefiPositions.Position> positions(List<CryptoMovement> movements,
                                                       Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                                       LocalDate day) {
    return walk(movements, prices, day).positions();
  }

  private record Walk(List<Account> accounts, List<DefiPositions.Position> positions) {
  }

  /** a position while walking: cost in, value back, days, assets, the account of its last return */
  private static final class Pos {
    BigDecimal cost = BigDecimal.ZERO;
    BigDecimal returned = BigDecimal.ZERO;
    LocalDate first;
    LocalDate last;
    LocalDate lastSend;
    LocalDate lastReturn;
    String returnSource;
    final java.util.Set<String> assetsIn = new java.util.TreeSet<>();
    final java.util.Set<String> assetsOut = new java.util.TreeSet<>();
    int sends;
    int returns;
  }

  private static Walk walk(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                           LocalDate day) {
    Map<String, Pos> positions = new TreeMap<>();
    Pricer pricer = new Pricer(movements, prices);
    Map<CryptoMovement, CryptoMovement> transfers = transfers(movements);
    java.util.Set<CryptoMovement> withdrawalsMatched = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    withdrawalsMatched.addAll(transfers.values());
    Map<CryptoMovement, BigDecimal> withdrawnCost = new java.util.IdentityHashMap<>();
    Map<String, BigDecimal[]> acc = new TreeMap<>();
    Map<String, BigDecimal> units = new TreeMap<>();
    Map<String, BigDecimal> cost = new TreeMap<>();
    for (CryptoMovement m : sorted(movements, transfers)) {
      if (m.getDay().isAfter(day)) {
        break;
      }
      BigDecimal[] a = acc.computeIfAbsent(m.getSource(), k -> zeros(9));
      String k = m.getSource() + "|" + m.getAsset();
      BigDecimal u = units.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal c = cost.getOrDefault(k, BigDecimal.ZERO);
      CryptoMovement.Kind kind = m.getKind();
      boolean euro = EURO.equals(m.getAsset());
      if (in(kind)) {
        BigDecimal value = pricer.value(m);
        CryptoMovement from = transfers.get(m);
        if (m.getPosition() != null) {
          Pos p = positions.computeIfAbsent(m.getPosition(), x -> new Pos());
          p.returned = p.returned.add(value);
          p.returns++;
          p.lastReturn = m.getDay();
          p.returnSource = m.getSource();
          p.first = p.first == null ? m.getDay() : p.first;
          p.last = m.getDay();
          p.assetsIn.add(m.getAsset());
          a[7] = a[7].add(value);
        } else if (from != null && withdrawnCost.containsKey(from)) {
          value = withdrawnCost.get(from);
          a[2] = a[2].add(value);
        } else if (kind == CryptoMovement.Kind.DEPOSIT || (kind == CryptoMovement.Kind.BUY && m.getTradedAt() == null && !euro)) {
          a[0] = a[0].add(value);
        }
        if (reward(kind)) {
          a[5] = a[5].add(value);
        }
        units.put(k, u.add(m.getUnits()));
        cost.put(k, c.add(value).add(nz(m.getFee())));
        continue;
      }
      BigDecimal share = u.signum() <= 0 ? BigDecimal.ONE : m.getUnits().divide(u, 12, RoundingMode.HALF_UP).min(BigDecimal.ONE);
      BigDecimal out = kind == CryptoMovement.Kind.SELL && m.getPurchaseValue() != null ? m.getPurchaseValue() : c.multiply(share);
      units.put(k, u.subtract(m.getUnits()));
      cost.put(k, c.subtract(out).max(BigDecimal.ZERO));
      if (kind == CryptoMovement.Kind.SELL) {
        a[4] = a[4].add(pricer.value(m)).subtract(out);
        if (m.getTradedAt() == null && !euro) {
          a[1] = a[1].add(pricer.value(m));
        }
      } else if (kind == CryptoMovement.Kind.FEE) {
        a[4] = a[4].subtract(out);
      } else if (m.getPosition() != null) {
        Pos p = positions.computeIfAbsent(m.getPosition(), x -> new Pos());
        p.cost = p.cost.add(out);
        p.sends++;
        p.lastSend = m.getDay();
        p.first = p.first == null ? m.getDay() : p.first;
        p.last = m.getDay();
        p.assetsOut.add(m.getAsset());
        a[6] = a[6].add(out);
      } else {
        withdrawnCost.put(m, out);
        if (withdrawalsMatched.contains(m)) {
          a[3] = a[3].add(pricer.value(m));
        } else {
          a[1] = a[1].add(pricer.value(m));
        }
      }
    }
    List<DefiPositions.Position> positionList = new ArrayList<>();
    positions.forEach((contract, p) -> {
      boolean closed = p.lastReturn != null && (p.lastSend == null || !p.lastSend.isAfter(p.lastReturn));
      BigDecimal gain = closed ? p.returned.subtract(p.cost) : null;
      if (closed && p.returnSource != null) {
        BigDecimal[] a = acc.computeIfAbsent(p.returnSource, k -> zeros(9));
        a[8] = a[8].add(gain);
      }
      positionList.add(new DefiPositions.Position(contract, null, null, null, p.first, p.last, s2(p.cost),
          s2(p.returned), gain == null ? null : s2(gain), closed ? DefiPositions.State.CLOSED : DefiPositions.State.OPEN,
          List.copyOf(p.assetsIn), List.copyOf(p.assetsOut), p.sends, p.returns));
    });
    Map<String, BigDecimal[]> held = new TreeMap<>();
    units.forEach((k, u) -> {
      String[] parts = k.split("\\|", 2);
      BigDecimal[] h = held.computeIfAbsent(parts[0], x -> zeros(2));
      if (u.abs().compareTo(DUST) >= 0) {
        BigDecimal p = pricer.on(parts[1], day);
        h[0] = h[0].add(p == null ? BigDecimal.ZERO : u.multiply(p));
        h[1] = h[1].add(cost.get(k));
      }
    });
    List<Account> out = new ArrayList<>();
    BigDecimal[] all = zeros(9);
    BigDecimal[] allHeld = zeros(2);
    for (Map.Entry<String, BigDecimal[]> e : acc.entrySet()) {
      BigDecimal[] a = e.getValue();
      BigDecimal[] h = held.getOrDefault(e.getKey(), zeros(2));
      out.add(account(e.getKey(), a, h));
      for (int i = 0; i < 9; i++) {
        all[i] = all[i].add(a[i]);
      }
      allHeld[0] = allHeld[0].add(h[0]);
      allHeld[1] = allHeld[1].add(h[1]);
    }
    // together: the moves between the accounts are neither in nor out
    all[2] = BigDecimal.ZERO;
    all[3] = BigDecimal.ZERO;
    out.add(account("ALL", all, allHeld));
    return new Walk(out, positionList);
  }

  private static Account account(String source, BigDecimal[] a, BigDecimal[] h) {
    return new Account(source, s2(a[0]), s2(a[1]), s2(a[2]), s2(a[3]), s2(h[0]), s2(h[1]), s2(h[0].subtract(h[1])),
        s2(a[4]), s2(a[5]), s2(a[7]), s2(a[6]), s2(a[8]));
  }

  private static BigDecimal[] zeros(int n) {
    BigDecimal[] z = new BigDecimal[n];
    java.util.Arrays.fill(z, BigDecimal.ZERO);
    return z;
  }

  private static BigDecimal s2(BigDecimal v) {
    return v.setScale(2, RoundingMode.HALF_UP);
  }

  /**
   * The transfers between the user's own accounts: each deposit with the withdrawal it comes from (same asset, another
   * source, the same day or a few days before, about the same units), each withdrawal used once.
   */
  static Map<CryptoMovement, CryptoMovement> transfers(List<CryptoMovement> movements) {
    Map<CryptoMovement, CryptoMovement> out = new java.util.IdentityHashMap<>();
    List<CryptoMovement> withdrawals = new ArrayList<>(movements.stream()
        .filter(m -> m.getKind() == CryptoMovement.Kind.WITHDRAWAL && m.getPosition() == null)
        .sorted(Comparator.comparing(CryptoMovement::getDay)).toList());
    List<CryptoMovement> deposits = new ArrayList<>(movements.stream()
        .filter(m -> m.getKind() == CryptoMovement.Kind.DEPOSIT && m.getPosition() == null)
        .sorted(Comparator.comparing(CryptoMovement::getDay)).toList());
    // 1. the same chain transaction (between the user's wallets)
    for (CryptoMovement d : new ArrayList<>(deposits)) {
      if (d.getChainTx() == null) {
        continue;
      }
      for (CryptoMovement w : withdrawals) {
        if (d.getChainTx().equals(w.getChainTx()) && w.getAsset().equals(d.getAsset())
            && !w.getSource().equals(d.getSource())) {
          out.put(d, w);
          withdrawals.remove(w);
          deposits.remove(d);
          break;
        }
      }
    }
    // 2. the same units on the same day (a day apart either way: the dates of an exchange and of the chain are taken
    //    in different time zones); 3. about the same units within TRANSFER_DAYS: the closest units first, not the first
    //    one that fits
    match(deposits, withdrawals, out, 1, EXACT_SHARE);
    match(deposits, withdrawals, out, TRANSFER_DAYS, TRANSFER_SHARE);
    return out;
  }

  /** units this close are the same transfer */
  static final BigDecimal EXACT_SHARE = new BigDecimal("0.0005");

  private static void match(List<CryptoMovement> deposits, List<CryptoMovement> withdrawals,
                            Map<CryptoMovement, CryptoMovement> out, int maxDays, BigDecimal share) {
    for (CryptoMovement d : new ArrayList<>(deposits)) {
      CryptoMovement best = null;
      BigDecimal bestDiff = null;
      for (CryptoMovement w : withdrawals) {
        long days = ChronoUnit.DAYS.between(w.getDay(), d.getDay());
        if (!w.getAsset().equals(d.getAsset()) || w.getSource().equals(d.getSource()) || days < -1 || days > maxDays) {
          continue;
        }
        // two chain movements are one transfer only in the same transaction (rule 1): units that look alike in two
        // transactions are two different moves with somebody else (a presale paid by one wallet, BNB from a third
        // party into another)
        if (d.getChainTx() != null && w.getChainTx() != null) {
          continue;
        }
        BigDecimal diff = w.getUnits().subtract(d.getUnits()).abs();
        if (diff.compareTo(w.getUnits().multiply(share)) <= 0 && (bestDiff == null || diff.compareTo(bestDiff) < 0)) {
          best = w;
          bestDiff = diff;
        }
      }
      if (best != null) {
        out.put(d, best);
        withdrawals.remove(best);
        deposits.remove(d);
      }
    }
  }

  /** the day a movement counts: a transfer's deposit never before its withdrawal */
  static LocalDate effectiveDay(CryptoMovement m, Map<CryptoMovement, CryptoMovement> transfers) {
    CryptoMovement from = transfers.get(m);
    return from != null && from.getDay().isAfter(m.getDay()) ? from.getDay() : m.getDay();
  }

  /** the holdings of {@code day}, by source and asset, the ones with units only; largest value first */
  public static List<Holding> holdings(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                       LocalDate day) {
    return holdings(movements, new Pricer(movements, prices), day);
  }

  static List<Holding> holdings(List<CryptoMovement> movements, Pricer pricer, LocalDate day) {
    return holdings(walk(movements, pricer, day), pricer, day);
  }

  private static List<Holding> holdings(State s, Pricer pricer, LocalDate day) {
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
    return sum(holdings(movements, pricer, day));
  }

  private static BigDecimal sum(List<Holding> holdings) {
    BigDecimal sum = BigDecimal.ZERO;
    for (Holding h : holdings) {
      sum = sum.add(nz(h.value()));
    }
    return sum;
  }

  /**
   * The value of many days of the same movements, as {@link #valueOn} gives it: the prices, the transfers between the
   * user's accounts and the order of the walk do not depend on the day, so they are made once, not once a day (the
   * pairing compares every deposit with every withdrawal). The days asked in order (oldest first) are one walk that goes
   * on ({@link Walker}); a day before the last one asked starts it again. The movements must not change while it is
   * used. Not for several threads.
   */
  public static final class Valuer {
    private final Pricer pricer;
    private final Map<CryptoMovement, CryptoMovement> transfers;
    private final List<CryptoMovement> order;
    private Walker walker;
    private LocalDate last;

    public Valuer(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices) {
      this.pricer = new Pricer(movements, prices);
      this.transfers = transfers(movements);
      this.order = sorted(movements, transfers);
    }

    public BigDecimal valueOn(LocalDate day) {
      if (walker == null || day.isBefore(last)) {
        walker = new Walker(pricer, transfers, order);
      }
      last = day;
      return sum(holdings(walker.advance(day), pricer, day));
    }
  }

  private static List<CryptoMovement> sorted(List<CryptoMovement> movements, Map<CryptoMovement, CryptoMovement> transfers) {
    List<CryptoMovement> list = new ArrayList<>(movements);
    // on the same day what comes in before what goes out; the deposit of a transfer after its withdrawal
    list.sort(Comparator.comparing((CryptoMovement m) -> effectiveDay(m, transfers))
        .thenComparing(m -> transfers.containsKey(m) ? 2 : in(m.getKind()) ? 0 : 1));
    return list;
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }
}
