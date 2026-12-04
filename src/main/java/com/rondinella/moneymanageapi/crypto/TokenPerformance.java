package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;

/**
 * What the user made on each token of his wallets (all of them, spam included: nothing is dropped), from his own swaps
 * only: a transaction where the wallet gave BNB (or WBNB, BUSD, USDT, USDC) and got the token is a buy, the other way
 * round a sale; the quote side is valued in euro and in BNB at the market price of that day. Realised gain: what the
 * sales brought less the cost of the share of units sold (the average cost of what was bought); what is still held is
 * worth today's price when the token counts today, else 0. Units that came or went without a swap (airdrops, transfers
 * between the wallets) are counted apart and cost nothing.
 * <p>And the wallets together: what came in from outside (from an address that is not one of them: an exchange, a
 * friend) and what went out, in euro of the day.
 */
public final class TokenPerformance {

  static final ZoneId ZONE = ZoneId.of("Europe/Rome");

  private TokenPerformance() {
  }

  public record Row(String contract, String symbol, String name, String verdict, String reason, boolean spam,
                    boolean countedToday, LocalDate firstBuy, LocalDate lastSell, int buys, int sells,
                    BigDecimal inBnb, BigDecimal inEur, BigDecimal outBnb, BigDecimal outEur,
                    BigDecimal unitsBought, BigDecimal unitsSold, BigDecimal unitsWithoutSwap, BigDecimal held,
                    BigDecimal realisedEur, BigDecimal realisedBnb, BigDecimal heldValueEur) {
  }

  /** the wallets together: in from outside, out to outside, in euro of the day; transfers between them do not count */
  public record Flows(BigDecimal inEur, BigDecimal outEur, BigDecimal inBnb, BigDecimal outBnb, int deposits,
                      int withdrawals, BigDecimal unpricedIn, BigDecimal unpricedOut) {
  }

  public record Result(Flows flows, BigDecimal realisedEur, BigDecimal realisedBnb, BigDecimal heldValueEur,
                       List<Row> tokens) {
  }

  private static final class Acc {
    LocalDate firstBuy;
    LocalDate lastSell;
    int buys;
    int sells;
    BigDecimal inBnb = BigDecimal.ZERO;
    BigDecimal inEur = BigDecimal.ZERO;
    BigDecimal outBnb = BigDecimal.ZERO;
    BigDecimal outEur = BigDecimal.ZERO;
    BigInteger bought = BigInteger.ZERO;
    BigInteger sold = BigInteger.ZERO;
    BigInteger free = BigInteger.ZERO;
    BigInteger net = BigInteger.ZERO;
  }

  /**
   * @param quotes    the contracts that are quote sides besides BNB (WBNB, BUSD, USDT, USDC) -> their asset name
   * @param own       the addresses of the user's wallets (lowercase)
   * @param held      raw units held today by contract, from the chain (summed over the wallets); missing: the transfers
   * @param todayEur  today's euro price a unit of the tokens that count today
   */
  public static Result compute(List<CryptoWalletTransfer> transfers, Map<String, CryptoWalletToken> tokens,
                               Map<String, String> quotes, Set<String> own,
                               Map<String, NavigableMap<LocalDate, BigDecimal>> stored, Map<String, BigInteger> held,
                               Map<String, BigDecimal> todayEur) {
    return compute(transfers, tokens, quotes, own, stored, held, todayEur, Set.of());
  }

  /**
   * The same, with the contracts of the DeFi positions ({@code positions}, see {@link DefiPositions}): what went into
   * them or came back from them is not money from or to outside the wallets.
   */
  public static Result compute(List<CryptoWalletTransfer> transfers, Map<String, CryptoWalletToken> tokens,
                               Map<String, String> quotes, Set<String> own,
                               Map<String, NavigableMap<LocalDate, BigDecimal>> stored, Map<String, BigInteger> held,
                               Map<String, BigDecimal> todayEur, Set<String> positions) {
    Map<String, List<CryptoWalletTransfer>> byTx = new LinkedHashMap<>();
    transfers.forEach(t -> byTx.computeIfAbsent(t.getWalletId() + ":" + t.getHash(), k -> new ArrayList<>()).add(t));
    Map<String, Acc> acc = new HashMap<>();
    BigDecimal inEur = BigDecimal.ZERO;
    BigDecimal outEur = BigDecimal.ZERO;
    BigDecimal inBnb = BigDecimal.ZERO;
    BigDecimal outBnb = BigDecimal.ZERO;
    BigDecimal unpricedIn = BigDecimal.ZERO;
    BigDecimal unpricedOut = BigDecimal.ZERO;
    int deposits = 0;
    int withdrawals = 0;
    for (List<CryptoWalletTransfer> legs : byTx.values()) {
      LocalDate day = legs.getFirst().getAt().atZone(ZONE).toLocalDate();
      BigDecimal bnbEur = price("BNB", day, stored);
      List<CryptoWalletTransfer> tokenLegs = new ArrayList<>();
      BigDecimal quoteEur = BigDecimal.ZERO;
      boolean quoteKnown = true;
      boolean hasQuote = false;
      // one quote given for another (BUSD for BNB through a router): a swap, not money from or to outside
      boolean quoteSwap = quoteSwap(legs, quotes);
      for (CryptoWalletTransfer t : legs) {
        if (t.getRaw() == null || t.getRaw().signum() == 0) {
          continue;
        }
        String q = t.getContract() == null ? "BNB" : quotes.get(t.getContract());
        if (q == null) {
          tokenLegs.add(t);
          continue;
        }
        hasQuote = true;
        BigDecimal p = price(q, day, stored);
        BigDecimal units = new BigDecimal(t.getRaw(), 18);
        BigDecimal eur = p == null ? null : units.multiply(p);
        if (eur == null) {
          quoteKnown = false;
          eur = BigDecimal.ZERO;
        }
        boolean in = CryptoWalletTransfer.IN.equals(t.getDirection());
        quoteEur = in ? quoteEur.add(eur) : quoteEur.subtract(eur);
        // money from or to outside the wallets: a quote moved alone, with an address that is not one of them
        if (!quoteSwap && legsOnlyQuotes(legs, quotes) && t.getCounterparty() != null && !own.contains(t.getCounterparty())
            && !positions.contains(t.getCounterparty().toLowerCase(java.util.Locale.ROOT))) {
          if (in) {
            deposits++;
            if (p == null) {
              unpricedIn = unpricedIn.add(units);
            }
            inEur = inEur.add(eur);
            inBnb = inBnb.add(bnbEur == null || bnbEur.signum() == 0 ? BigDecimal.ZERO : eur.divide(bnbEur, 18, RoundingMode.HALF_UP));
          } else {
            withdrawals++;
            if (p == null) {
              unpricedOut = unpricedOut.add(units);
            }
            outEur = outEur.add(eur);
            outBnb = outBnb.add(bnbEur == null || bnbEur.signum() == 0 ? BigDecimal.ZERO : eur.divide(bnbEur, 18, RoundingMode.HALF_UP));
          }
        }
      }
      // a swap: one token against the quotes, the quotes going the other way
      if (tokenLegs.size() == 1 && hasQuote && quoteKnown) {
        CryptoWalletTransfer t = tokenLegs.getFirst();
        Acc a = acc.computeIfAbsent(t.getContract(), k -> new Acc());
        boolean in = CryptoWalletTransfer.IN.equals(t.getDirection());
        BigDecimal eur = quoteEur.abs();
        BigDecimal bnb = bnbEur == null || bnbEur.signum() == 0 ? BigDecimal.ZERO : eur.divide(bnbEur, 18, RoundingMode.HALF_UP);
        if (in && quoteEur.signum() < 0) {
          a.buys++;
          a.inEur = a.inEur.add(eur);
          a.inBnb = a.inBnb.add(bnb);
          a.bought = a.bought.add(t.getRaw());
          a.net = a.net.add(t.getRaw());
          a.firstBuy = a.firstBuy == null || day.isBefore(a.firstBuy) ? day : a.firstBuy;
          continue;
        }
        if (!in && quoteEur.signum() > 0) {
          a.sells++;
          a.outEur = a.outEur.add(eur);
          a.outBnb = a.outBnb.add(bnb);
          a.sold = a.sold.add(t.getRaw());
          a.net = a.net.subtract(t.getRaw());
          a.lastSell = a.lastSell == null || day.isAfter(a.lastSell) ? day : a.lastSell;
          continue;
        }
      }
      // not a swap: units in or out without a price (airdrops, transfers between the wallets, token for token)
      for (CryptoWalletTransfer t : tokenLegs) {
        Acc a = acc.computeIfAbsent(t.getContract(), k -> new Acc());
        boolean in = CryptoWalletTransfer.IN.equals(t.getDirection());
        a.net = in ? a.net.add(t.getRaw()) : a.net.subtract(t.getRaw());
        if (in && (t.getCounterparty() == null || !own.contains(t.getCounterparty()))) {
          a.free = a.free.add(t.getRaw());
        }
      }
    }
    List<Row> rows = new ArrayList<>();
    BigDecimal realised = BigDecimal.ZERO;
    BigDecimal realisedBnb = BigDecimal.ZERO;
    BigDecimal heldValue = BigDecimal.ZERO;
    for (Map.Entry<String, Acc> e : acc.entrySet()) {
      CryptoWalletToken token = tokens.get(e.getKey());
      Acc a = e.getValue();
      Integer dec = token == null ? null : token.getDecimals();
      BigInteger heldRaw = held.containsKey(e.getKey()) ? held.get(e.getKey()) : a.net.max(BigInteger.ZERO);
      // the share of what was had that was sold (reflection tokens may sell more than they bought)
      BigInteger had = a.bought.add(a.free);
      BigDecimal share = had.signum() == 0 ? BigDecimal.ZERO
          : new BigDecimal(a.sold).divide(new BigDecimal(had), 12, RoundingMode.HALF_UP).min(BigDecimal.ONE);
      if (heldRaw.signum() == 0 && a.sells > 0) {
        share = BigDecimal.ONE;
      }
      BigDecimal cost = a.inEur.multiply(share);
      BigDecimal gain = a.outEur.subtract(cost).setScale(2, RoundingMode.HALF_UP);
      BigDecimal gainBnb = a.outBnb.subtract(a.inBnb.multiply(share)).setScale(6, RoundingMode.HALF_UP);
      boolean counted = token != null && token.counted();
      BigDecimal heldUnits = dec == null ? null : new BigDecimal(heldRaw, dec).stripTrailingZeros();
      BigDecimal value = counted && heldUnits != null && todayEur.get(e.getKey()) != null
          ? heldUnits.multiply(todayEur.get(e.getKey())).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
      realised = realised.add(gain);
      realisedBnb = realisedBnb.add(gainBnb);
      heldValue = heldValue.add(value);
      rows.add(new Row(e.getKey(), token == null ? "?" : token.getSymbol(), token == null ? null : token.getName(),
          token == null || token.getVerdict() == null ? null : token.getVerdict().name(),
          token == null ? null : token.getReason(), token != null && !token.inHistory(), counted, a.firstBuy, a.lastSell,
          a.buys, a.sells, a.inBnb.setScale(6, RoundingMode.HALF_UP), a.inEur.setScale(2, RoundingMode.HALF_UP),
          a.outBnb.setScale(6, RoundingMode.HALF_UP), a.outEur.setScale(2, RoundingMode.HALF_UP),
          units(a.bought, dec), units(a.sold, dec), units(a.free, dec), heldUnits, gain, gainBnb, value));
    }
    rows.sort(Comparator.comparing(Row::realisedEur).reversed().thenComparing(Row::symbol));
    Flows flows = new Flows(inEur.setScale(2, RoundingMode.HALF_UP), outEur.setScale(2, RoundingMode.HALF_UP),
        inBnb.setScale(6, RoundingMode.HALF_UP), outBnb.setScale(6, RoundingMode.HALF_UP), deposits, withdrawals,
        unpricedIn, unpricedOut);
    return new Result(flows, realised, realisedBnb, heldValue, rows);
  }

  /**
   * the rows with the realised gain of the market view where it has the token ({@code walked}: euro by contract, the
   * sales of the wallets in the portfolio walk, where units that came without a swap carry the cost they had in the
   * account they came from); winners first again
   */
  public static Result withWalkedGains(Result r, Map<String, BigDecimal> walked) {
    List<Row> rows = new ArrayList<>();
    BigDecimal total = BigDecimal.ZERO;
    for (Row x : r.tokens()) {
      BigDecimal g = walked.get(x.contract());
      Row y = g == null ? x : new Row(x.contract(), x.symbol(), x.name(), x.verdict(), x.reason(), x.spam(), x.countedToday(),
          x.firstBuy(), x.lastSell(), x.buys(), x.sells(), x.inBnb(), x.inEur(), x.outBnb(), x.outEur(), x.unitsBought(),
          x.unitsSold(), x.unitsWithoutSwap(), x.held(), g.setScale(2, RoundingMode.HALF_UP), x.realisedBnb(), x.heldValueEur());
      rows.add(y);
      total = total.add(y.realisedEur());
    }
    rows.sort(Comparator.comparing(Row::realisedEur).reversed().thenComparing(Row::symbol));
    return new Result(r.flows(), total, r.realisedBnb(), r.heldValueEur(), rows);
  }

  /** only quotes moved, one in and another out: one quote swapped for another */
  static boolean quoteSwap(List<CryptoWalletTransfer> legs, Map<String, String> quotes) {
    if (!legsOnlyQuotes(legs, quotes)) {
      return false;
    }
    Set<String> in = new java.util.HashSet<>();
    Set<String> out = new java.util.HashSet<>();
    for (CryptoWalletTransfer t : legs) {
      if (t.getRaw() == null || t.getRaw().signum() == 0) {
        continue;
      }
      String q = t.getContract() == null ? "BNB" : quotes.get(t.getContract());
      (CryptoWalletTransfer.IN.equals(t.getDirection()) ? in : out).add(q);
    }
    return !in.isEmpty() && !out.isEmpty() && !in.equals(out);
  }

  private static boolean legsOnlyQuotes(List<CryptoWalletTransfer> legs, Map<String, String> quotes) {
    return legs.stream().allMatch(t -> t.getContract() == null || quotes.containsKey(t.getContract())
        || t.getRaw() == null || t.getRaw().signum() == 0);
  }

  private static BigDecimal units(BigInteger raw, Integer dec) {
    return dec == null ? null : new BigDecimal(raw, dec).stripTrailingZeros();
  }

  /** the market price of a quote on a day (a week old at most); USD stablecoins without one: as USDT */
  static BigDecimal price(String asset, LocalDate day, Map<String, NavigableMap<LocalDate, BigDecimal>> stored) {
    NavigableMap<LocalDate, BigDecimal> s = WalletPrices.market(asset, stored);
    if (s == null && !asset.equals("USDT") && !asset.equals("BNB")) {
      s = stored.get("USDT");
    }
    Map.Entry<LocalDate, BigDecimal> e = s == null ? null : s.floorEntry(day);
    return e == null || ChronoUnit.DAYS.between(e.getKey(), day) > 7 ? null : e.getValue();
  }
}
