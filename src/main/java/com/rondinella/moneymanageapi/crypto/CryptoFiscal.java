package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * The crypto as the tax return sees it (Italy, L. 197/2022, art. 67 c. 1 c-sexies TUIR; Agenzia delle Entrate, circ.
 * 30/E 2023): which disposals realise a gain, and the fiscal cost of what is held. The market view (cost = what came in
 * was worth) stays in {@link CryptoPortfolio}.
 * <ul>
 *   <li>Every asset is of a class ({@link #classOf}): euro (fiat), e-money tokens ({@link #EMT}: USDC, EURC...), the
 *   other stablecoins (USDT, BUSD...: their status is uncertain) and crypto.</li>
 *   <li>A trade: the rows of one source at the same time ({@code tradedAt}, Binance), what went out (SELL) and what came
 *   in (BUY). A row without the time (Revolut statements, files imported before the time was kept) is a trade of its own:
 *   a lot sold for euro.</li>
 *   <li>Each lot given in a trade is split over the classes received (by their value): one {@link Disposal} each, of an
 *   {@link Operation}. To euro is always taxable; between crypto, and between stablecoins, never; crypto to stablecoins
 *   (and back) as the user's {@link Rule} says.</li>
 *   <li>A taxable disposal realises value less fiscal cost, and what is received costs what it is worth. A disposal that
 *   is not taxable realises nothing: what is received takes over the fiscal cost of what was given.</li>
 *   <li>The rest as in {@link CryptoPortfolio}: average cost by source and asset, the purchase value of a Revolut lot,
 *   transfers between the user's sources keep their cost, fees lose theirs.</li>
 * </ul>
 */
public final class CryptoFiscal {

  private CryptoFiscal() {
  }

  public enum AssetClass {
    FIAT,
    CRYPTO,
    /** e-money tokens (MiCA): a claim on the issuer in a fiat currency */
    EMT_STABLECOIN,
    /** stablecoins that are not e-money tokens: how they are taxed is uncertain */
    OTHER_STABLECOIN
  }

  public enum Operation {
    CRYPTO_TO_EUR,
    STABLE_TO_EUR,
    CRYPTO_TO_EMT,
    CRYPTO_TO_OTHER_STABLE,
    CRYPTO_TO_CRYPTO,
    STABLE_TO_CRYPTO,
    STABLE_TO_STABLE
  }

  /** the e-money tokens; the other stablecoins are the USD ones of {@link CryptoHistory#USD_STABLE} that are not here */
  public static final Set<String> EMT = Set.of("USDC", "EURC", "EUROC", "EURI");

  public static AssetClass classOf(String asset) {
    if (CryptoPortfolio.EURO.equals(asset)) {
      return AssetClass.FIAT;
    }
    if (EMT.contains(asset)) {
      return AssetClass.EMT_STABLECOIN;
    }
    return CryptoHistory.USD_STABLE.contains(asset) ? AssetClass.OTHER_STABLECOIN : AssetClass.CRYPTO;
  }

  static boolean stable(AssetClass c) {
    return c == AssetClass.EMT_STABLECOIN || c == AssetClass.OTHER_STABLECOIN;
  }

  /** what a lot of class {@code given} turns into when it becomes {@code received} */
  public static Operation operation(AssetClass given, AssetClass received) {
    boolean fromStable = stable(given);
    return switch (received) {
      case FIAT -> fromStable ? Operation.STABLE_TO_EUR : Operation.CRYPTO_TO_EUR;
      case EMT_STABLECOIN -> fromStable ? Operation.STABLE_TO_STABLE : Operation.CRYPTO_TO_EMT;
      case OTHER_STABLECOIN -> fromStable ? Operation.STABLE_TO_STABLE : Operation.CRYPTO_TO_OTHER_STABLE;
      case CRYPTO -> fromStable ? Operation.STABLE_TO_CRYPTO : Operation.CRYPTO_TO_CRYPTO;
    };
  }

  /**
   * Which exchanges between crypto and stablecoins the user counts as taxable (both ways): with e-money tokens, with the
   * other stablecoins. To euro is always taxable, between crypto (or between stablecoins) never.
   */
  public record Rule(boolean cryptoToEmt, boolean cryptoToOtherStable) {

    /** the Agenzia's reading: e-money tokens are not crypto of the same function; the other stablecoins, to be safe */
    public static final Rule AGENZIA = new Rule(true, true);

    /** {@code given}: the class of the lot given (it tells which switch a stablecoin to crypto exchange follows) */
    public boolean taxable(Operation op, AssetClass given) {
      return switch (op) {
        case CRYPTO_TO_EUR, STABLE_TO_EUR -> true;
        case CRYPTO_TO_CRYPTO, STABLE_TO_STABLE -> false;
        case CRYPTO_TO_EMT -> cryptoToEmt;
        case CRYPTO_TO_OTHER_STABLE -> cryptoToOtherStable;
        case STABLE_TO_CRYPTO -> given == AssetClass.EMT_STABLECOIN ? cryptoToEmt : cryptoToOtherStable;
      };
    }
  }

  /** a lot given (or the part of it that became one class): its value, fiscal cost and gain (0 when not taxable) */
  public record Disposal(String source, String asset, LocalDate day, Operation operation, boolean taxable,
                         BigDecimal value, BigDecimal cost, BigDecimal gain) {
  }

  /** the disposals up to a day, and the units and fiscal cost by "source|asset" on that day */
  public record Result(List<Disposal> disposals, Map<String, BigDecimal> units, Map<String, BigDecimal> cost) {

    /** what selling everything for euro on {@code day} would realise: value less fiscal cost (priced holdings only) */
    public BigDecimal latentGain(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                                 LocalDate day) {
      CryptoPortfolio.Pricer pricer = new CryptoPortfolio.Pricer(movements, prices);
      BigDecimal sum = BigDecimal.ZERO;
      for (Map.Entry<String, BigDecimal> e : units.entrySet()) {
        String asset = e.getKey().split("\\|", 2)[1];
        if (e.getValue().abs().compareTo(DUST) < 0 || CryptoPortfolio.EURO.equals(asset)) {
          continue;
        }
        BigDecimal price = pricer.on(asset, day);
        if (price != null) {
          sum = sum.add(e.getValue().multiply(price)).subtract(cost.getOrDefault(e.getKey(), BigDecimal.ZERO));
        }
      }
      return sum.setScale(2, RoundingMode.HALF_UP);
    }
  }

  private static final BigDecimal DUST = new BigDecimal("0.00000001");

  /** one step of the walk: a trade (several rows) or a single row */
  private record Step(LocalDate day, int order, LocalDateTime time, List<CryptoMovement> rows) {
  }

  public static Result walk(List<CryptoMovement> movements, Map<String, NavigableMap<LocalDate, BigDecimal>> prices,
                            Rule rule, LocalDate day) {
    return walk(movements, new CryptoPortfolio.Pricer(movements, prices), rule, day);
  }

  static Result walk(List<CryptoMovement> movements, CryptoPortfolio.Pricer pricer, Rule rule, LocalDate day) {
    Map<String, BigDecimal> units = new TreeMap<>();
    Map<String, BigDecimal> cost = new TreeMap<>();
    Map<CryptoMovement, CryptoMovement> transfers = CryptoPortfolio.transfers(movements);
    Map<CryptoMovement, BigDecimal> withdrawnCost = new IdentityHashMap<>();
    List<Disposal> disposals = new ArrayList<>();
    for (Step step : steps(movements, transfers, day)) {
      if (step.rows().size() > 1 || step.time() != null) {
        trade(step.rows(), pricer, rule, units, cost, disposals);
        continue;
      }
      CryptoMovement m = step.rows().get(0);
      String k = m.getSource() + "|" + m.getAsset();
      BigDecimal u = units.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal c = cost.getOrDefault(k, BigDecimal.ZERO);
      if (CryptoPortfolio.in(m.getKind())) {
        BigDecimal value = pricer.value(m);
        CryptoMovement from = transfers.get(m);
        if (from != null && withdrawnCost.containsKey(from)) {
          value = withdrawnCost.get(from);
        }
        units.put(k, u.add(m.getUnits()));
        cost.put(k, c.add(value).add(nz(m.getFee())));
        continue;
      }
      BigDecimal out = outCost(m, u, c);
      units.put(k, u.subtract(m.getUnits()));
      cost.put(k, c.subtract(out).max(BigDecimal.ZERO));
      if (m.getKind() == CryptoMovement.Kind.SELL) {
        // a lot sold on its own: for euro
        if (!CryptoPortfolio.EURO.equals(m.getAsset())) {
          AssetClass given = classOf(m.getAsset());
          Operation op = operation(given, AssetClass.FIAT);
          disposals.add(disposal(m, op, rule.taxable(op, given), pricer.value(m), out));
        }
      } else if (m.getKind() == CryptoMovement.Kind.WITHDRAWAL) {
        withdrawnCost.put(m, out);
      }
    }
    return new Result(disposals, units, cost);
  }

  /** the fiscal cost of the units a row takes out: the purchase value of a Revolut lot, else the average cost */
  private static BigDecimal outCost(CryptoMovement m, BigDecimal units, BigDecimal cost) {
    if (m.getKind() == CryptoMovement.Kind.SELL && m.getPurchaseValue() != null) {
      return m.getPurchaseValue();
    }
    BigDecimal share = units.signum() <= 0 ? BigDecimal.ONE
        : m.getUnits().divide(units, 12, RoundingMode.HALF_UP).min(BigDecimal.ONE);
    return cost.multiply(share);
  }

  /** a trade: each lot given split over the classes received; what is received costs its value or the cost carried */
  private static void trade(List<CryptoMovement> rows, CryptoPortfolio.Pricer pricer, Rule rule,
                            Map<String, BigDecimal> units, Map<String, BigDecimal> cost, List<Disposal> disposals) {
    List<CryptoMovement> given = rows.stream().filter(m -> m.getKind() == CryptoMovement.Kind.SELL).toList();
    List<CryptoMovement> received = rows.stream().filter(m -> m.getKind() != CryptoMovement.Kind.SELL).toList();
    Map<AssetClass, BigDecimal> receivedValue = new EnumMap<>(AssetClass.class);
    Map<CryptoMovement, BigDecimal> valueOf = new IdentityHashMap<>();
    for (CryptoMovement r : received) {
      BigDecimal v = pricer.value(r);
      valueOf.put(r, v);
      receivedValue.merge(classOf(r.getAsset()), v, BigDecimal::add);
    }
    BigDecimal receivedTotal = receivedValue.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal givenTotal = BigDecimal.ZERO;
    for (CryptoMovement g : given) {
      BigDecimal v = pricer.value(g);
      valueOf.put(g, v);
      givenTotal = givenTotal.add(v);
    }
    // the fiscal cost of what is received, by class
    Map<AssetClass, BigDecimal> basis = new EnumMap<>(AssetClass.class);
    for (CryptoMovement g : given) {
      String k = g.getSource() + "|" + g.getAsset();
      BigDecimal u = units.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal c = cost.getOrDefault(k, BigDecimal.ZERO);
      BigDecimal out = outCost(g, u, c);
      units.put(k, u.subtract(g.getUnits()));
      cost.put(k, c.subtract(out).max(BigDecimal.ZERO));
      BigDecimal value = valueOf.get(g);
      // the share of what is received that this lot paid for
      BigDecimal weight = givenTotal.signum() > 0 ? value.divide(givenTotal, 12, RoundingMode.HALF_UP)
          : BigDecimal.ONE.divide(BigDecimal.valueOf(given.size()), 12, RoundingMode.HALF_UP);
      AssetClass from = classOf(g.getAsset());
      if (receivedTotal.signum() <= 0) {
        // nothing priced comes in: sold for euro
        if (from != AssetClass.FIAT) {
          Operation op = operation(from, AssetClass.FIAT);
          disposals.add(disposal(g, op, rule.taxable(op, from), value, out));
        }
        continue;
      }
      for (Map.Entry<AssetClass, BigDecimal> e : receivedValue.entrySet()) {
        BigDecimal share = e.getValue().divide(receivedTotal, 12, RoundingMode.HALF_UP);
        BigDecimal market = e.getValue().multiply(weight);
        if (from == AssetClass.FIAT) {
          basis.merge(e.getKey(), market, BigDecimal::add);
          continue;
        }
        Operation op = operation(from, e.getKey());
        boolean taxable = rule.taxable(op, from);
        BigDecimal partCost = out.multiply(share);
        disposals.add(disposal(g, op, taxable, value.multiply(share), partCost));
        basis.merge(e.getKey(), taxable ? market : partCost, BigDecimal::add);
      }
    }
    for (CryptoMovement r : received) {
      String k = r.getSource() + "|" + r.getAsset();
      AssetClass c = classOf(r.getAsset());
      BigDecimal v = valueOf.get(r);
      BigDecimal b;
      if (given.isEmpty()) {
        b = v;
      } else {
        BigDecimal ofClass = receivedValue.get(c);
        b = ofClass.signum() > 0 ? basis.getOrDefault(c, BigDecimal.ZERO).multiply(v).divide(ofClass, 12, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;
      }
      units.merge(k, r.getUnits(), BigDecimal::add);
      cost.merge(k, b.add(nz(r.getFee())), BigDecimal::add);
    }
  }

  private static Disposal disposal(CryptoMovement m, Operation op, boolean taxable, BigDecimal value, BigDecimal cost) {
    BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
    BigDecimal c = cost.setScale(2, RoundingMode.HALF_UP);
    return new Disposal(m.getSource(), m.getAsset(), m.getDay(), op, taxable, v, c,
        taxable ? v.subtract(c) : BigDecimal.ZERO.setScale(2));
  }

  /**
   * The steps up to {@code day} in order: by day; first what comes in on its own, then the trades by time (rows with the
   * same source and time), then what goes out on its own, the deposits of transfers last.
   */
  private static List<Step> steps(List<CryptoMovement> movements, Map<CryptoMovement, CryptoMovement> transfers,
                                  LocalDate day) {
    Map<String, List<CryptoMovement>> trades = new LinkedHashMap<>();
    List<Step> out = new ArrayList<>();
    for (CryptoMovement m : movements) {
      if (m.getDay().isAfter(day)) {
        continue;
      }
      boolean leg = m.getKind() == CryptoMovement.Kind.BUY || m.getKind() == CryptoMovement.Kind.SELL;
      if (leg && m.getTradedAt() != null) {
        trades.computeIfAbsent(m.getSource() + "|" + m.getTradedAt(), k -> new ArrayList<>()).add(m);
        continue;
      }
      int order = transfers.containsKey(m) ? 3 : CryptoPortfolio.in(m.getKind()) ? 0 : 2;
      out.add(new Step(CryptoPortfolio.effectiveDay(m, transfers), order, null, List.of(m)));
    }
    trades.values().forEach(rows -> out.add(new Step(rows.get(0).getDay(), 1, rows.get(0).getTradedAt(), rows)));
    out.sort(Comparator.comparing(Step::day).thenComparing(Step::order)
        .thenComparing(Step::time, Comparator.nullsFirst(Comparator.naturalOrder())));
    return out;
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }
}
