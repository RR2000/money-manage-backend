package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * The euro price of a wallet token on each past day, never taken from a later day:
 * <ol>
 *   <li>the market's daily price (the stored one; BTCB as BTC, WBNB as BNB), up to a week old;</li>
 *   <li>else the price of the user's own last swap of it (against BNB, WBNB, BUSD, USDT or USDC in the same
 *   transaction), for at most {@value #SWAP_DAYS} days;</li>
 *   <li>else 0: no price known that day (a dead market stays at 0).</li>
 * </ol>
 * A market whose prices are more than ten times away from the user's own swaps is another coin with the same symbol
 * and is not used. Today a token the user does not count (illiquid, no price, not checked) is worth 0: "illiquid" is
 * about today's value only, not about its past.
 */
public final class WalletPrices {

  /** how long the price of an own swap stands for the days after it */
  public static final int SWAP_DAYS = 30;
  /** how old a market price may be */
  static final int MARKET_DAYS = 7;
  static final LocalDate BEFORE_ALL = LocalDate.of(2000, 1, 1);
  static final Map<String, String> ALIASES = Map.of("BTCB", "BTC", "WBNB", "BNB");

  private WalletPrices() {
  }

  /** the market series of an asset, through its alias; null: none */
  static NavigableMap<LocalDate, BigDecimal> market(String asset, Map<String, NavigableMap<LocalDate, BigDecimal>> stored) {
    NavigableMap<LocalDate, BigDecimal> own = stored.get(asset);
    if (own != null && !own.isEmpty()) {
      return own;
    }
    String alias = ALIASES.get(asset);
    NavigableMap<LocalDate, BigDecimal> other = alias == null ? null : stored.get(alias);
    return other == null || other.isEmpty() ? null : other;
  }

  /** the price series of one asset as described above; {@code implied}: euro a unit of the own swaps, by day */
  static NavigableMap<LocalDate, BigDecimal> series(NavigableMap<LocalDate, BigDecimal> market,
                                                    NavigableMap<LocalDate, BigDecimal> implied, LocalDate today,
                                                    boolean countedToday) {
    TreeMap<LocalDate, BigDecimal> out = new TreeMap<>();
    out.put(BEFORE_ALL, BigDecimal.ZERO);
    if (market != null && !trusted(market, implied)) {
      market = null;
    }
    if (market != null) {
      market.headMap(today, true).forEach(out::put);
      LocalDate last = market.headMap(today, true).isEmpty() ? null : market.headMap(today, true).lastKey();
      if (last != null && ChronoUnit.DAYS.between(last, today) > MARKET_DAYS) {
        out.put(last.plusDays(MARKET_DAYS + 1), BigDecimal.ZERO);
      }
    }
    if (implied != null) {
      for (Map.Entry<LocalDate, BigDecimal> e : implied.headMap(today, true).entrySet()) {
        Map.Entry<LocalDate, BigDecimal> m = market == null ? null : market.floorEntry(e.getKey());
        if (m == null || ChronoUnit.DAYS.between(m.getKey(), e.getKey()) > MARKET_DAYS) {
          out.put(e.getKey(), e.getValue());
          LocalDate end = e.getKey().plusDays(SWAP_DAYS + 1);
          // the swap's price stands until a newer price, at most SWAP_DAYS days
          if (out.subMap(e.getKey(), false, end, false).isEmpty() && (market == null || market.subMap(e.getKey(), false, end, false).isEmpty())) {
            out.putIfAbsent(end, BigDecimal.ZERO);
          }
        }
      }
    }
    if (!countedToday) {
      out.tailMap(today, true).clear();
      out.put(today, BigDecimal.ZERO);
    }
    return out;
  }

  /** the market is the same coin: its prices on the days of the own swaps are within ten times of them (median) */
  static boolean trusted(NavigableMap<LocalDate, BigDecimal> market, NavigableMap<LocalDate, BigDecimal> implied) {
    if (implied == null || implied.isEmpty()) {
      return true;
    }
    List<BigDecimal> ratios = new ArrayList<>();
    implied.forEach((day, p) -> {
      Map.Entry<LocalDate, BigDecimal> m = market.floorEntry(day);
      if (m != null && ChronoUnit.DAYS.between(m.getKey(), day) <= 3 && p.signum() > 0 && m.getValue().signum() > 0) {
        ratios.add(m.getValue().divide(p, 10, RoundingMode.HALF_UP));
      }
    });
    if (ratios.isEmpty()) {
      return true;
    }
    ratios.sort(null);
    BigDecimal median = ratios.get(ratios.size() / 2);
    return median.compareTo(BigDecimal.TEN) <= 0 && median.compareTo(new BigDecimal("0.1")) >= 0;
  }

  /** one leg of a transaction: the asset, its units, in or out */
  record Leg(String asset, BigDecimal units, boolean in) {
  }

  /**
   * the euro price a unit of the tokens swapped against a quote asset ({@code quotes}: BNB, WBNB, BUSD, USDT, USDC),
   * by asset and day (the euro of the quote side over the units of the token side, summed over the day)
   */
  static Map<String, NavigableMap<LocalDate, BigDecimal>> implied(Map<String, List<Leg>> legsByTransaction,
                                                                Map<String, LocalDate> dayByTransaction,
                                                                Collection<String> quotes,
                                                                Map<String, NavigableMap<LocalDate, BigDecimal>> stored) {
    Map<String, Map<LocalDate, BigDecimal[]>> sums = new HashMap<>();
    legsByTransaction.forEach((tx, legs) -> {
      List<Leg> quoteLegs = legs.stream().filter(l -> quotes.contains(l.asset())).toList();
      List<Leg> tokenLegs = legs.stream().filter(l -> !quotes.contains(l.asset())).toList();
      if (quoteLegs.size() != 1 || tokenLegs.size() != 1 || quoteLegs.getFirst().in() == tokenLegs.getFirst().in()
          || tokenLegs.getFirst().units().signum() <= 0) {
        return;
      }
      LocalDate day = dayByTransaction.get(tx);
      Leg q = quoteLegs.getFirst();
      NavigableMap<LocalDate, BigDecimal> qs = market(q.asset(), stored);
      Map.Entry<LocalDate, BigDecimal> qp = qs == null ? null : qs.floorEntry(day);
      if (qp == null || ChronoUnit.DAYS.between(qp.getKey(), day) > MARKET_DAYS) {
        return;
      }
      BigDecimal[] s = sums.computeIfAbsent(tokenLegs.getFirst().asset(), k -> new HashMap<>())
          .computeIfAbsent(day, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
      s[0] = s[0].add(q.units().multiply(qp.getValue()));
      s[1] = s[1].add(tokenLegs.getFirst().units());
    });
    Map<String, NavigableMap<LocalDate, BigDecimal>> out = new HashMap<>();
    sums.forEach((asset, days) -> {
      TreeMap<LocalDate, BigDecimal> m = new TreeMap<>();
      days.forEach((d, s) -> m.put(d, s[0].divide(s[1], 18, RoundingMode.HALF_UP)));
      out.put(asset, m);
    });
    return out;
  }

  /**
   * the values of the wallet swaps (BUY and SELL of a wallet source at the same time): what went out is worth its units
   * at the prices of the day, and what came in is worth the same in total (split by their own values, else evenly);
   * when nothing that went out has a price, what came in gives the value
   */
  static void valueSwaps(List<CryptoMovement> movements, CryptoPortfolio.Pricer pricer, String sourcePrefix) {
    Map<String, List<CryptoMovement>> trades = new HashMap<>();
    for (CryptoMovement m : movements) {
      if (m.getTradedAt() != null && m.getSource().startsWith(sourcePrefix)
          && (m.getKind() == CryptoMovement.Kind.BUY || m.getKind() == CryptoMovement.Kind.SELL)) {
        trades.computeIfAbsent(m.getSource() + "|" + m.getTradedAt(), k -> new ArrayList<>()).add(m);
      }
    }
    for (List<CryptoMovement> legs : trades.values()) {
      List<CryptoMovement> outs = legs.stream().filter(m -> m.getKind() == CryptoMovement.Kind.SELL).toList();
      List<CryptoMovement> ins = legs.stream().filter(m -> m.getKind() == CryptoMovement.Kind.BUY).toList();
      BigDecimal outTotal = BigDecimal.ZERO;
      BigDecimal inTotal = BigDecimal.ZERO;
      for (CryptoMovement m : outs) {
        outTotal = outTotal.add(value(m, pricer));
      }
      for (CryptoMovement m : ins) {
        inTotal = inTotal.add(value(m, pricer));
      }
      BigDecimal total = outTotal.signum() > 0 ? outTotal : inTotal;
      split(outs, outTotal, total, pricer);
      split(ins, inTotal, total, pricer);
    }
  }

  private static BigDecimal value(CryptoMovement m, CryptoPortfolio.Pricer pricer) {
    BigDecimal p = pricer.on(m.getAsset(), m.getDay());
    return p == null ? BigDecimal.ZERO : m.getUnits().multiply(p);
  }

  private static void split(List<CryptoMovement> legs, BigDecimal own, BigDecimal total, CryptoPortfolio.Pricer pricer) {
    for (CryptoMovement m : legs) {
      BigDecimal v = own.signum() > 0
          ? total.multiply(value(m, pricer)).divide(own, 10, RoundingMode.HALF_UP)
          : total.divide(BigDecimal.valueOf(legs.size()), 10, RoundingMode.HALF_UP);
      m.setValue(v.setScale(2, RoundingMode.HALF_UP));
    }
  }

  static BigDecimal units(BigInteger raw, int decimals) {
    return new BigDecimal(raw, decimals);
  }
}
