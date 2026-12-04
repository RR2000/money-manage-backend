package com.rondinella.moneymanageapi.brokertransactions;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionService;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.common.Utils;
import com.rondinella.moneymanageapi.common.dtos.GraphPointsDto;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import com.rondinella.moneymanageapi.stocks.Stock;
import com.rondinella.moneymanageapi.stocks.StockPrices;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class BrokerTransactionService {
  public enum BrokerName {
    Degiro,
    Sanpaolo
  }

  final
  BrokerTransactionRepository brokerTransactionRepository;
  final
  BankTransactionService bankTransactionService;
  final
  StockPrices stockPrices;
  final ImportLog log;

  public BrokerTransactionService(BrokerTransactionRepository brokerTransactionRepository, BankTransactionService bankTransactionService,
                                  StockPrices stockPrices, ImportLog log) {
    this.brokerTransactionRepository = brokerTransactionRepository;
    this.stockPrices = stockPrices;
    this.bankTransactionService = bankTransactionService;
    this.log = log;
  }

  /** One execution as the API shows it: what was imported, never converted. */
  public record View(long id, Timestamp datetime, String isin, String description, BigDecimal quantity,
                     BigDecimal price, BigDecimal fee, String currency, String feeCurrency, String orderId) {
  }

  /** The executions, oldest first (by moment, then id); only those of {@code isin} when given. */
  public List<View> list(String isin) {
    List<BrokerTransaction> rows = isin == null || isin.isBlank() ? brokerTransactionRepository.findAllByOrderByDatetimeAscIdAsc()
        : brokerTransactionRepository.findByIsinOrderByDatetime(isin.strip());
    return rows.stream().map(t -> new View(t.getId(), t.getDatetime(), t.getIsin(), t.getDescription(), t.getQuantity(),
        t.getStockPrice(), t.getFee(), t.getCurrency(), t.getFeeCurrency(), t.getOrderId())).toList();
  }

  /** One execution deleted; 404 when it is not there. */
  public void delete(long id) {
    BrokerTransaction t = brokerTransactionRepository.findById(id)
        .orElseThrow(() -> new ApiError(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "TRANSACTION_NOT_FOUND"));
    brokerTransactionRepository.delete(t);
  }

  public List<String> findAllIsin() {
    return brokerTransactionRepository.findDistinctIsin();
  }

  /**
   * Monthly value of every ISIN (price times the quantity held that day) and their total, plus the deposits on the
   * Degiro account. Prices come from the database ({@link StockPrices}), the quantities from one read of the
   * transactions of each ISIN: no query per point.
   */
  public GraphPointsDto worthGraph(Timestamp fromTimestamp, Timestamp toTimestamp) {
    Utils.requireSaneRange(fromTimestamp, toTimestamp);
    GraphPointsDto result = new GraphPointsDto();
    List<String> isinList = findAllIsin();
    stockPrices.refresh(isinList);

    for (String isin : isinList) {
      List<BrokerTransaction> transactions = brokerTransactionRepository.findByIsinOrderByDatetime(isin);
      int next = 0;
      BigDecimal totalQuantity = BigDecimal.ZERO;
      boolean bought = false;
      for (Stock quote : stockPrices.between(isin, fromTimestamp, toTimestamp)) {
        String dateString = Utils.convertDateToString(quote.getDatetime());
        Timestamp dateTimestamp = Utils.stringToTimestamp(dateString);
        // quantity held at the start of that day: the transactions until then
        while (next < transactions.size() && !transactions.get(next).getDatetime().after(dateTimestamp)) {
          totalQuantity = totalQuantity.add(transactions.get(next).getQuantity());
          next++;
        }
        if (quote.getClose() != null && (totalQuantity.compareTo(BigDecimal.ZERO) > 0 || bought)) {
          result.addPoint(isin, dateString, quote.getClose().multiply(totalQuantity));
          bought = true;
        }
      }
    }

    result.addPoints("Degiro", bankTransactionService.getDailyDepositSum("degiro", fromTimestamp, toTimestamp));

    result.addTotalColumn("Total Worth", isinList);

    return result;
  }

  /**
   * Adds the executions of a Degiro export without doubling what is there. With an order id, an execution is the same
   * when order id, moment, ISIN, quantity and price are the same; rows imported before the order id was read (no order
   * id) are found by moment, ISIN, quantity and price and get it. Without an order id, by moment, ISIN, quantity and
   * price. Equal executions are counted: n in the file and m already there update m rows and add n - m.
   */
  private List<BrokerTransaction> addTrades(List<DegiroCsv.Trade> trades) {
    List<Planned> planned = plan(trades, true);
    List<BrokerTransaction> saved = brokerTransactionRepository.saveAllAndFlush(planned.stream().map(Planned::row).toList());
    int there = (int) planned.stream().filter(Planned::there).count();
    log.record(ImportKind.DEGIRO_TRANSACTIONS.name(), null, null, planned.size() - there, there, null, true, null);
    return saved;
  }

  /** one row of the file: the execution it is (one there, updated; or a new one), and whether it was there */
  private record Planned(DegiroCsv.Trade trade, BrokerTransaction row, boolean there) {
  }

  /**
   * What the rows of the file are, nothing saved (see {@link #addTrades}). {@code write}: the rows there get what the
   * file says (exact price, product, fee, currencies, order id); otherwise they are left untouched (a check).
   */
  private List<Planned> plan(List<DegiroCsv.Trade> trades, boolean write) {
    List<Planned> out = new ArrayList<>();
    Set<Long> claimed = new HashSet<>();
    Map<List<Object>, List<BrokerTransaction>> byMoment = new HashMap<>();
    for (DegiroCsv.Trade trade : trades) {
      List<BrokerTransaction> there = byMoment.computeIfAbsent(List.of(trade.isin(), trade.datetime().toInstant()),
          k -> brokerTransactionRepository.findByIsinAndDatetimeOrderByIdAsc(trade.isin(), trade.datetime()));
      BrokerTransaction row = null;
      if (trade.orderId() != null) {
        row = first(there, claimed, r -> trade.orderId().equals(r.getOrderId()) && same(r, trade));
      }
      if (row == null) {
        row = first(there, claimed, r -> r.getOrderId() == null && same(r, trade));
      }
      boolean found = row != null;
      if (row == null) {
        row = new BrokerTransaction();
        row.setDatetime(trade.datetime());
        row.setIsin(trade.isin());
        row.setQuantity(trade.quantity());
        row.setStockPrice(trade.price());
      } else {
        claimed.add(row.getId());
        if (!write) {
          out.add(new Planned(trade, row, true));
          continue;
        }
        // a row of the old import has the price rounded: it gets the exact one
        row.setStockPrice(trade.price());
      }
      row.setDescription(trade.product());
      row.setFee(trade.fee());
      if (trade.currency() != null) {
        row.setCurrency(trade.currency());
      }
      if (trade.feeCurrency() != null) {
        row.setFeeCurrency(trade.feeCurrency());
      }
      if (trade.orderId() != null) {
        row.setOrderId(trade.orderId());
      }
      out.add(new Planned(trade, row, found));
    }
    return out;
  }

  /**
   * The same execution: same quantity and price. A row of the old import (no currency and no order id) has the price
   * rounded to the cent: it is the same when the exact price rounds to it.
   */
  static boolean same(BrokerTransaction row, DegiroCsv.Trade trade) {
    if (row.getQuantity() == null || row.getQuantity().compareTo(trade.quantity()) != 0 || row.getStockPrice() == null) {
      return false;
    }
    if (row.getStockPrice().compareTo(trade.price()) == 0) {
      return true;
    }
    boolean old = row.getCurrency() == null && (row.getOrderId() == null || row.getOrderId().isBlank());
    return old && row.getStockPrice().compareTo(trade.price().setScale(2, RoundingMode.HALF_UP)) == 0;
  }

  /**
   * A Degiro export checked, nothing written: how many rows are there already and how many would be added; among the new
   * ones those that look like one already there (same ISIN, day and quantity, price within a cent), which an import
   * with other prices or times would double; the conversions of the file; the days of the file and of what is there.
   */
  public record Check(int rows, int matched, int fresh, List<View> freshRows, List<Lookalike> lookalikes,
                      List<ConversionView> conversions, LocalDate fileFrom, LocalDate fileTo, LocalDate thereFrom,
                      LocalDate thereTo) {
  }

  /** a new row of a file and the one already there it looks like */
  public record Lookalike(View fresh, View there) {
  }

  /** a conversion (product change, merger, new ISIN): the row out and the row in */
  public record ConversionView(View out, View in) {
  }

  public Check check(String csvData) {
    List<DegiroCsv.Trade> trades = readTrades(csvData);
    List<Planned> planned = plan(trades, false);
    List<BrokerTransaction> all = brokerTransactionRepository.findAllByOrderByDatetimeAscIdAsc();
    List<View> fresh = new ArrayList<>();
    List<Lookalike> lookalikes = new ArrayList<>();
    for (Planned p : planned) {
      if (p.there()) {
        continue;
      }
      View v = view(p.row());
      fresh.add(v);
      all.stream().filter(t -> lookalike(t, p.row())).findFirst()
          .ifPresent(t -> lookalikes.add(new Lookalike(v, view(t))));
    }
    List<BrokerTransaction> rows = planned.stream().map(Planned::row).toList();
    List<ConversionView> conversions = Conversions.find(rows).stream()
        .map(c -> new ConversionView(view(c.out()), view(c.in()))).toList();
    return new Check(planned.size(), (int) planned.stream().filter(Planned::there).count(), fresh.size(),
        fresh.stream().limit(MAX_LISTED).toList(), lookalikes.stream().limit(MAX_LISTED).toList(), conversions,
        rows.stream().map(BrokerTransactionService::day).min(LocalDate::compareTo).orElse(null),
        rows.stream().map(BrokerTransactionService::day).max(LocalDate::compareTo).orElse(null),
        all.stream().map(BrokerTransactionService::day).min(LocalDate::compareTo).orElse(null),
        all.stream().map(BrokerTransactionService::day).max(LocalDate::compareTo).orElse(null));
  }

  public static final int MAX_LISTED = 200;

  /**
   * What is there, looked at: the copies an import made of rows already there (one from an old import, with the price
   * rounded and no order id, one from a newer import with the exact price; the copy to take out is the old one); the
   * conversions; the sales that are not conversions.
   */
  public record Review(List<Copy> copies, List<ConversionView> conversions, List<View> sales) {
  }

  /** a row imported twice: the one to keep and the copy to take out */
  public record Copy(View keep, View drop) {
  }

  public Review review() {
    List<BrokerTransaction> all = brokerTransactionRepository.findAllByOrderByDatetimeAscIdAsc();
    List<Copy> copies = new ArrayList<>();
    Set<Long> dropped = new HashSet<>();
    for (BrokerTransaction old : all) {
      if (old.getCurrency() != null || (old.getOrderId() != null && !old.getOrderId().isBlank())) {
        continue;
      }
      all.stream().filter(t -> t != old && t.getCurrency() != null && !dropped.contains(t.getId())
              && copies.stream().noneMatch(c -> c.keep().id() == t.getId())
              && sameMinute(t, old) && t.getIsin().equals(old.getIsin())
              && t.getQuantity().compareTo(old.getQuantity()) == 0
              && t.getStockPrice().setScale(2, RoundingMode.HALF_UP).compareTo(old.getStockPrice()) == 0)
          .findFirst().ifPresent(t -> {
            dropped.add(old.getId());
            copies.add(new Copy(view(t), view(old)));
          });
    }
    List<Conversions.Pair> pairs = Conversions.find(all);
    Set<Long> converted = new HashSet<>();
    pairs.forEach(p -> converted.add(p.out().getId()));
    return new Review(copies,
        pairs.stream().map(p -> new ConversionView(view(p.out()), view(p.in()))).toList(),
        all.stream().filter(t -> t.getQuantity() != null && t.getQuantity().signum() < 0 && !converted.contains(t.getId()))
            .map(BrokerTransactionService::view).toList());
  }

  /** a row and a new one: same ISIN, day and quantity, prices within a cent */
  private static boolean lookalike(BrokerTransaction there, BrokerTransaction fresh) {
    return there.getIsin() != null && there.getIsin().equals(fresh.getIsin()) && day(there).equals(day(fresh))
        && there.getQuantity() != null && there.getQuantity().compareTo(fresh.getQuantity()) == 0
        && there.getStockPrice() != null
        && there.getStockPrice().subtract(fresh.getStockPrice()).abs().compareTo(new BigDecimal("0.01")) <= 0;
  }

  private static boolean sameMinute(BrokerTransaction a, BrokerTransaction b) {
    return a.getDatetime().toLocalDateTime().withSecond(0).withNano(0)
        .equals(b.getDatetime().toLocalDateTime().withSecond(0).withNano(0));
  }

  private static LocalDate day(BrokerTransaction t) {
    return t.getDatetime().toLocalDateTime().toLocalDate();
  }

  private static View view(BrokerTransaction t) {
    return new View(t.getId() == null ? 0 : t.getId(), t.getDatetime(), t.getIsin(), t.getDescription(), t.getQuantity(),
        t.getStockPrice(), t.getFee(), t.getCurrency(), t.getFeeCurrency(), t.getOrderId());
  }

  /** the units of a Degiro portfolio export (or typed) against the ones money counts, ISIN by ISIN */
  public record Reconciliation(List<UnitsRow> rows, int mismatches) {
  }

  /** {@code broker} null: not in the broker's list; {@code money} zero: not in money */
  public record UnitsRow(String isin, String name, BigDecimal broker, BigDecimal money, BigDecimal difference) {
  }

  /** the broker's units by ISIN against money's ({@code moneyUnits}, by ISIN), names from the file or the trades */
  public Reconciliation reconcile(Map<String, BigDecimal> brokerUnits, Map<String, String> names,
                                  Map<String, BigDecimal> moneyUnits) {
    Set<String> isins = new java.util.TreeSet<>(brokerUnits.keySet());
    moneyUnits.forEach((isin, q) -> {
      if (q.signum() != 0) {
        isins.add(isin);
      }
    });
    List<UnitsRow> rows = new ArrayList<>();
    int mismatches = 0;
    for (String isin : isins) {
      BigDecimal broker = brokerUnits.get(isin);
      BigDecimal mine = moneyUnits.getOrDefault(isin, BigDecimal.ZERO);
      BigDecimal diff = mine.subtract(broker == null ? BigDecimal.ZERO : broker);
      if (diff.signum() != 0) {
        mismatches++;
      }
      String name = names.get(isin);
      if (name == null) {
        List<BrokerTransaction> trades = brokerTransactionRepository.findByIsinOrderByDatetime(isin);
        name = trades.isEmpty() ? null : trades.getLast().getDescription();
      }
      rows.add(new UnitsRow(isin, name, broker, mine.stripTrailingZeros(), diff.stripTrailingZeros()));
    }
    return new Reconciliation(rows, mismatches);
  }

  private static BrokerTransaction first(List<BrokerTransaction> rows, Set<Long> claimed,
                                         java.util.function.Predicate<BrokerTransaction> test) {
    return rows.stream().filter(r -> !claimed.contains(r.getId()) && test.test(r)).findFirst().orElse(null);
  }

  /** the executions of a Degiro export; 400 CSV_EMPTY or CSV_UNREADABLE */
  private static List<DegiroCsv.Trade> readTrades(String csvData) {
    if (csvData == null || csvData.isBlank()) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "CSV_EMPTY", "The CSV is empty");
    }
    try {
      return DegiroCsv.trades(csvData);
    } catch (Exception e) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "CSV_UNREADABLE", "Cannot read the Degiro CSV", e);
    }
  }

  public List<BrokerTransaction> addTransactionsFromCsv(String csvData, BrokerName bankName) {
    if (csvData == null || csvData.isBlank()) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "CSV_EMPTY", "The CSV is empty");
    }
    try {
      return switch (bankName) {
        case Degiro -> addTrades(DegiroCsv.trades(csvData));
        case Sanpaolo -> throw new RuntimeException("Sanpaolo not implemented yet");
      };
    } catch (Exception e) {
      // unreadable file or not a Degiro export: the user's fault, not a server error (and no detail of the rows)
      throw new ApiError(HttpStatus.BAD_REQUEST, "CSV_UNREADABLE", "Cannot read the " + bankName + " CSV", e);
    }
  }

}
