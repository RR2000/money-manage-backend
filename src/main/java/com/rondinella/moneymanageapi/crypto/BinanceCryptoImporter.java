package com.rondinella.moneymanageapi.crypto;

import com.opencsv.CSVReader;
import org.springframework.stereotype.Component;

import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The transaction history of Binance (CSV: Time, Account, Operation, Coin, Change, Remark; the user id column is never
 * read): one row per change of a coin's balance, a trade being several rows at the same time (bought, sold, fee).
 * <ul>
 *   <li>Moves inside the account are not movements: Spot, Funding, margin and futures wallets, Launchpool. Simple Earn:
 *   what is subscribed stays owned; what is redeemed beyond it is interest (EARN_REWARD).</li>
 *   <li>A margin loan: the coins borrowed come in (DEPOSIT, at the price of the day) and go out when repaid
 *   (WITHDRAWAL); what is repaid beyond the loan is its interest (FEE). So the coins spent with borrowed money never
 *   make the units go below zero (which would break the average cost).</li>
 *   <li>Deposits and withdrawals (also of euro to a bank) are DEPOSIT and WITHDRAWAL: transfers, no gain.</li>
 *   <li>Rewards: staking (STAKING_REWARD); Earn interest, airdrops, vouchers (EARN_REWARD).</li>
 *   <li>Fees and taxes paid in a coin: FEE.</li>
 *   <li>Everything else is a trade leg: in BUY, out SELL. When the trade has a euro leg, the other legs get their euro
 *   value from it; otherwise the value is left to the prices of that day (CryptoPortfolio). Euro itself is an asset
 *   worth 1.</li>
 * </ul>
 */
@Component
public class BinanceCryptoImporter implements CryptoImporter {

  public static final String SOURCE = "BINANCE";
  public static final String EURO = "EUR";
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
  private static final Set<String> INSIDE = Set.of("Launchpool Subscription/Redemption", "Inter-Wallet Transfer",
      "Transfer Between Spot and Funding", "Transfer Between Spot and UM Futures");
  private static final Set<String> FEES = Set.of("Fee", "Transaction Fee", "Tax Liquidation", "Tax Payment");
  private static final Set<String> EARN = Set.of("Simple Earn Flexible Interest", "Airdrop Assets",
      "Launchpool Airdrop - User Claim Distribution", "Cash Voucher Distribution");

  record Line(int n, LocalDateTime time, String account, String operation, String coin, BigDecimal change) {
  }

  @Override
  public String source() {
    return SOURCE;
  }

  @Override
  public List<CryptoMovement> read(String text) {
    List<Line> lines = lines(text);
    Map<String, BigDecimal> earn = new HashMap<>();
    Map<String, BigDecimal> loans = new HashMap<>();
    Map<LocalDateTime, List<CryptoMovement>> byTime = new LinkedHashMap<>();
    Map<CryptoMovement, String> content = new LinkedHashMap<>();
    for (Line l : lines) {
      BigDecimal units = l.change().abs();
      if (units.signum() == 0) {
        continue;
      }
      String op = l.operation();
      CryptoMovement.Kind kind;
      if (INSIDE.contains(op)) {
        continue;
      } else if (op.equals("Simple Earn Flexible Subscription")) {
        earn.merge(l.coin(), units, BigDecimal::add);
        continue;
      } else if (op.equals("Simple Earn Flexible Redemption")) {
        BigDecimal pool = earn.getOrDefault(l.coin(), BigDecimal.ZERO);
        BigDecimal principal = units.min(pool);
        earn.put(l.coin(), pool.subtract(principal));
        units = units.subtract(principal);
        if (units.signum() == 0) {
          continue;
        }
        kind = CryptoMovement.Kind.EARN_REWARD;
      } else if (op.equals("Isolated Margin Loan")) {
        loans.merge(l.coin(), units, BigDecimal::add);
        kind = CryptoMovement.Kind.DEPOSIT;
      } else if (op.equals("Isolated Margin Repayment")) {
        BigDecimal loan = loans.getOrDefault(l.coin(), BigDecimal.ZERO);
        BigDecimal principal = units.min(loan);
        loans.put(l.coin(), loan.subtract(principal));
        BigDecimal interest = units.subtract(principal);
        if (principal.signum() > 0) {
          add(l, "Isolated Margin Repayment (loan)", CryptoMovement.Kind.WITHDRAWAL, principal, byTime, content);
        }
        if (interest.signum() == 0) {
          continue;
        }
        units = interest;
        kind = CryptoMovement.Kind.FEE;
      } else if (op.equals("Deposit")) {
        kind = CryptoMovement.Kind.DEPOSIT;
      } else if (op.equals("Withdraw") || op.equals("Fiat Withdraw")) {
        kind = CryptoMovement.Kind.WITHDRAWAL;
      } else if (op.equals("Transfer")) {
        kind = l.change().signum() > 0 ? CryptoMovement.Kind.DEPOSIT : CryptoMovement.Kind.WITHDRAWAL;
      } else if (op.equals("ETH 2.0 Staking Rewards")) {
        kind = CryptoMovement.Kind.STAKING_REWARD;
      } else if (EARN.contains(op)) {
        kind = CryptoMovement.Kind.EARN_REWARD;
      } else if (FEES.contains(op)) {
        kind = CryptoMovement.Kind.FEE;
      } else {
        kind = l.change().signum() > 0 ? CryptoMovement.Kind.BUY : CryptoMovement.Kind.SELL;
      }
      add(l, op, kind, units, byTime, content);
    }
    byTime.values().forEach(BinanceCryptoImporter::valueFromEuro);
    // stable keys: the content of the row and how many equal rows came before it
    Map<String, Integer> seen = new HashMap<>();
    List<CryptoMovement> out = new ArrayList<>();
    content.forEach((m, c) -> {
      int n = seen.merge(c, 1, Integer::sum);
      m.setKey(sha(SOURCE + "|" + c + "|" + n));
      out.add(m);
    });
    return out;
  }

  private static void add(Line l, String op, CryptoMovement.Kind kind, BigDecimal units,
                          Map<LocalDateTime, List<CryptoMovement>> byTime, Map<CryptoMovement, String> content) {
    CryptoMovement m = new CryptoMovement();
    m.setSource(SOURCE);
    m.setKind(kind);
    m.setDay(l.time().toLocalDate());
    m.setTradedAt(l.time());
    m.setAsset(l.coin());
    m.setUnits(units);
    m.setFee(BigDecimal.ZERO);
    if (EURO.equals(l.coin())) {
      m.setValue(units.setScale(2, RoundingMode.HALF_UP));
      m.setUnitPrice(BigDecimal.ONE);
    }
    byTime.computeIfAbsent(l.time(), k -> new ArrayList<>()).add(m);
    content.put(m, String.join("|", l.time().toString(), l.account(), op, kind.name(), l.coin(),
        units.stripTrailingZeros().toPlainString()));
  }

  /**
   * A trade with a euro leg: its euro is the value of the legs of the other side, when they are all of one coin (shared
   * by their units); e.g. DOT bought with 12.86 EUR: the DOT is worth 12.86.
   */
  static void valueFromEuro(List<CryptoMovement> trade) {
    for (CryptoMovement.Kind euroSide : List.of(CryptoMovement.Kind.SELL, CryptoMovement.Kind.BUY)) {
      CryptoMovement.Kind other = euroSide == CryptoMovement.Kind.SELL ? CryptoMovement.Kind.BUY : CryptoMovement.Kind.SELL;
      BigDecimal euro = trade.stream().filter(m -> m.getKind() == euroSide && EURO.equals(m.getAsset()))
          .map(CryptoMovement::getUnits).reduce(BigDecimal.ZERO, BigDecimal::add);
      List<CryptoMovement> legs = trade.stream().filter(m -> m.getKind() == other && !EURO.equals(m.getAsset())).toList();
      // the euro is the whole of its side (with a coin beside it, the euro is only part of what the legs are worth)
      boolean onlyEuro = trade.stream().noneMatch(m -> m.getKind() == euroSide && !EURO.equals(m.getAsset()));
      if (euro.signum() == 0 || !onlyEuro || legs.isEmpty()
          || legs.stream().map(CryptoMovement::getAsset).distinct().count() != 1) {
        continue;
      }
      BigDecimal units = legs.stream().map(CryptoMovement::getUnits).reduce(BigDecimal.ZERO, BigDecimal::add);
      for (CryptoMovement m : legs) {
        BigDecimal value = euro.multiply(m.getUnits()).divide(units, 2, RoundingMode.HALF_UP);
        m.setValue(value);
        m.setUnitPrice(euro.divide(units, 10, RoundingMode.HALF_UP));
      }
    }
  }

  /** the columns read (the user id column is never read) */
  public static final List<String> COLUMNS = List.of("Time", "Account", "Operation", "Coin", "Change");

  /** the columns by name, without the byte order mark */
  private static Map<String, Integer> header(String[] header) {
    Map<String, Integer> h = new HashMap<>();
    for (int i = 0; i < header.length; i++) {
      h.put(header[i].strip().replace("﻿", ""), i);
    }
    return h;
  }

  /** whether a header line is the one of the transaction history: all the {@link #COLUMNS} */
  public static boolean isHeader(String[] header) {
    return header != null && header(header).keySet().containsAll(COLUMNS);
  }

  static List<Line> lines(String text) {
    List<Line> out = new ArrayList<>();
    try (CSVReader reader = new CSVReader(new StringReader(text))) {
      String[] header = reader.readNext();
      if (header == null) {
        return out;
      }
      Map<String, Integer> h = header(header);
      for (String need : COLUMNS) {
        if (!h.containsKey(need)) {
          throw new IllegalArgumentException("not a Binance transaction history: no column " + need);
        }
      }
      String[] r;
      int n = 1;
      while ((r = reader.readNext()) != null) {
        n++;
        if (r.length <= h.get("Change") || r[h.get("Time")].isBlank()) {
          continue;
        }
        out.add(new Line(n, LocalDateTime.parse(r[h.get("Time")].strip(), TIME), r[h.get("Account")].strip(),
            r[h.get("Operation")].strip(), r[h.get("Coin")].strip().toUpperCase(java.util.Locale.ROOT),
            new BigDecimal(r[h.get("Change")].strip())));
      }
    } catch (java.io.IOException | com.opencsv.exceptions.CsvValidationException e) {
      throw new IllegalArgumentException("cannot read the file: " + e.getMessage(), e);
    }
    return out;
  }

  private static String sha(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
