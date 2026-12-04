package com.rondinella.moneymanageapi.crypto;

import com.opencsv.CSVReader;
import org.springframework.stereotype.Component;

import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * The crypto part of Revolut's consolidated statement: the sections "Transaction statement (only sales)", "(only
 * acquisitions)", "(only deposits)", "(only acquisitions via Learn & Earn)", "(only acquisitions via Staking)", each a
 * header row and rows with dates as dd.MM.yy. A lot sold whose purchase is not a row of its own (bought long ago,
 * before what the statement shows) becomes an IMPLIED_BUY on its purchase day, so the units add up.
 */
@Component
public class RevolutCryptoImporter implements CryptoImporter {

  public static final String SOURCE = "REVOLUT";
  /** the title of a crypto section (the interest of a savings account has one too: no crypto row follows it) */
  public static final String SECTION = "Transaction statement (only";
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yy");

  @Override
  public String source() {
    return SOURCE;
  }

  @Override
  public List<CryptoMovement> read(String text) {
    List<String[]> lines = new ArrayList<>();
    try (CSVReader reader = new CSVReader(new StringReader(text))) {
      String[] line;
      while ((line = reader.readNext()) != null) {
        lines.add(line);
      }
    } catch (Exception e) {
      throw new IllegalArgumentException("unreadable statement", e);
    }
    List<CryptoMovement> out = new ArrayList<>();
    CryptoMovement.Kind kind = null;
    Map<String, Integer> header = null;
    for (String[] r : lines) {
      String first = r.length == 0 ? "" : r[0].strip();
      if (first.startsWith(SECTION)) {
        kind = kindOf(first);
        header = null;
        continue;
      }
      if (first.isEmpty() || first.startsWith("---")) {
        continue;
      }
      if (kind == null) {
        continue;
      }
      LocalDate day = day(first);
      if (day == null) {
        if (header == null && r.length > 2) {
          header = new HashMap<>();
          for (int i = 0; i < r.length; i++) {
            header.put(r[i].strip(), i);
          }
        } else if (!first.equals("Total")) {
          // another part of the statement: the crypto sections are over
          kind = first.startsWith("Transaction statement") ? kind : null;
        }
        continue;
      }
      if (header != null) {
        out.add(movement(kind, day, r, header));
      }
    }
    // a lot sold that no inflow explains: its purchase, before what the statement shows
    List<CryptoMovement> implied = new ArrayList<>();
    for (CryptoMovement sell : out) {
      if (sell.getKind() != CryptoMovement.Kind.SELL || sell.getPurchaseDay() == null) {
        continue;
      }
      boolean explained = out.stream().anyMatch(m -> m.getKind() != CryptoMovement.Kind.SELL
          && m.getAsset().equals(sell.getAsset()) && m.getDay().equals(sell.getPurchaseDay())
          && m.getUnits().compareTo(sell.getUnits()) == 0);
      if (!explained) {
        CryptoMovement buy = new CryptoMovement();
        buy.setKind(CryptoMovement.Kind.IMPLIED_BUY);
        buy.setDay(sell.getPurchaseDay());
        buy.setAsset(sell.getAsset());
        buy.setUnits(sell.getUnits());
        buy.setValue(sell.getPurchaseValue());
        buy.setUnitPrice(sell.getUnits().signum() == 0 ? null
            : sell.getPurchaseValue().divide(sell.getUnits(), 10, java.math.RoundingMode.HALF_UP));
        buy.setFee(BigDecimal.ZERO);
        implied.add(buy);
      }
    }
    out.addAll(implied);
    // stable keys: the content of the row and how many equal rows came before it
    Map<String, Integer> seen = new HashMap<>();
    for (CryptoMovement m : out) {
      m.setSource(SOURCE);
      String content = String.join("|", m.getKind().name(), m.getDay().toString(), m.getAsset(),
          m.getUnits().stripTrailingZeros().toPlainString(), m.getValue() == null ? "" : m.getValue().stripTrailingZeros().toPlainString(),
          m.getPurchaseDay() == null ? "" : m.getPurchaseDay().toString());
      int n = seen.merge(content, 1, Integer::sum);
      m.setKey(sha(SOURCE + "|" + content + "|" + n));
    }
    return out;
  }

  private static CryptoMovement.Kind kindOf(String title) {
    String t = title.toLowerCase();
    if (t.contains("sales")) {
      return CryptoMovement.Kind.SELL;
    }
    if (t.contains("staking")) {
      return CryptoMovement.Kind.STAKING_REWARD;
    }
    if (t.contains("learn")) {
      return CryptoMovement.Kind.LEARN_REWARD;
    }
    if (t.contains("deposits")) {
      return CryptoMovement.Kind.DEPOSIT;
    }
    if (t.contains("withdrawals")) {
      return CryptoMovement.Kind.WITHDRAWAL;
    }
    return CryptoMovement.Kind.BUY;
  }

  private static CryptoMovement movement(CryptoMovement.Kind kind, LocalDate day, String[] r, Map<String, Integer> h) {
    CryptoMovement m = new CryptoMovement();
    m.setKind(kind);
    m.setDay(day);
    m.setAsset(get(r, h, "Description & symbol").strip().toUpperCase());
    if (kind == CryptoMovement.Kind.SELL) {
      m.setUnits(number(get(r, h, "Units sold")));
      m.setUnitPrice(number(get(r, h, "Unit price (on Sale date)")));
      m.setValue(number(get(r, h, "Value (of Sale)")));
      m.setPurchaseDay(day(get(r, h, "Date (of Purchase)")));
      m.setPurchaseValue(number(get(r, h, "Value (of Purchase)")));
      m.setFee(BigDecimal.ZERO);
    } else {
      m.setUnits(number(first(r, h, "Units purchased", "Units deposited", "Units received", "Units withdrawn")));
      m.setUnitPrice(number(get(r, h, "Unit price")));
      m.setValue(number(first(r, h, "Purchase value", "Deposited value", "Received value", "Withdrawn value")));
      m.setFee(number(get(r, h, "Fees")));
    }
    return m;
  }

  private static String first(String[] r, Map<String, Integer> h, String... names) {
    for (String n : names) {
      if (h.containsKey(n)) {
        return get(r, h, n);
      }
    }
    return "";
  }

  private static String get(String[] r, Map<String, Integer> h, String name) {
    Integer i = h.get(name);
    return i == null || i >= r.length ? "" : r[i].strip();
  }

  static LocalDate day(String text) {
    try {
      return LocalDate.parse(text.strip(), DAY);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** "+ €0.22", "- €1.50", "2,941.9981", "-€1.28": the number, without its sign (amounts are kept positive) */
  static BigDecimal number(String text) {
    String digits = text == null ? "" : text.replaceAll("[^0-9.]", "");
    return digits.isEmpty() ? BigDecimal.ZERO : new BigDecimal(digits);
  }

  private static String sha(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
