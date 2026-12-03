package com.rondinella.moneymanageapi.brokertransactions;

import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.investments.Portfolio;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping(path = "/api/brokers/transactions", produces = "application/json")
public class BrokerTransactionsController {
  final
  BrokerTransactionService brokerTransactionService;
  final Portfolio portfolio;

  public BrokerTransactionsController(BrokerTransactionService brokerTransactionService, Portfolio portfolio) {
    this.brokerTransactionService = brokerTransactionService;
    this.portfolio = portfolio;
  }

  @PostMapping(value = "/upload", consumes = "text/csv")
  public ResponseEntity<?> upload(@RequestBody String csvData) {
    return ResponseEntity.status(HttpStatus.CREATED).body(brokerTransactionService.addTransactionsFromCsv(csvData, BrokerTransactionService.BrokerName.Degiro));
  }

  /** A Degiro transactions export checked before the upload: nothing is written. */
  @PostMapping(value = "/check", consumes = "text/csv")
  public BrokerTransactionService.Check check(@RequestBody String csvData) {
    return brokerTransactionService.check(csvData);
  }

  /** The executions at the broker, oldest first; only one ISIN with {@code isin}. */
  @GetMapping
  public List<BrokerTransactionService.View> list(@RequestParam(required = false) String isin) {
    return brokerTransactionService.list(isin);
  }

  /** Copies made by an import, conversions, sales: what to look at. Nothing is changed. */
  @GetMapping("/review")
  public BrokerTransactionService.Review review() {
    return brokerTransactionService.review();
  }

  /** The units of a Degiro portfolio export (Portfolio.csv) against the ones in money. Nothing is written. */
  @PostMapping(value = "/reconcile", consumes = "text/csv")
  public BrokerTransactionService.Reconciliation reconcile(@RequestBody String csvData) {
    List<DegiroCsv.Holding> holdings;
    try {
      holdings = DegiroCsv.portfolio(csvData == null ? "" : csvData);
    } catch (Exception e) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "CSV_UNREADABLE", "Cannot read the Degiro portfolio", e);
    }
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    Map<String, String> names = new HashMap<>();
    holdings.forEach(h -> {
      units.put(h.isin(), h.quantity());
      names.put(h.isin(), h.product());
    });
    return brokerTransactionService.reconcile(units, names, portfolio.units());
  }

  /** one ISIN and its units, as the broker shows them */
  public record Units(String isin, BigDecimal units) {
  }

  /** The units typed by hand, ISIN by ISIN, against the ones in money. Nothing is written. */
  @PostMapping(value = "/reconcile", consumes = "application/json")
  public BrokerTransactionService.Reconciliation reconcileTyped(@RequestBody List<Units> typed) {
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    for (Units u : typed == null ? List.<Units>of() : typed) {
      if (u == null || u.isin() == null || u.isin().isBlank() || u.units() == null || u.units().signum() < 0) {
        throw new ApiError(HttpStatus.BAD_REQUEST, "UNITS_INVALID", "UNITS_INVALID");
      }
      units.merge(u.isin().strip().toUpperCase(java.util.Locale.ROOT), u.units(), BigDecimal::add);
    }
    return brokerTransactionService.reconcile(units, Map.of(), portfolio.units());
  }

  /** One execution taken out (e.g. one imported twice): the positions are worked out again from the rest. */
  @DeleteMapping("/{id:\\d+}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    brokerTransactionService.delete(id);
    return ResponseEntity.noContent().build();
  }
}
