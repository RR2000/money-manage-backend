package com.rondinella.moneymanageapi.brokertransactions;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping(path = "/api/brokers/transactions", produces = "application/json")
public class BrokerTransactionsController {
  final
  BrokerTransactionService brokerTransactionService;

  public BrokerTransactionsController(BrokerTransactionService brokerTransactionService) {
    this.brokerTransactionService = brokerTransactionService;
  }

  @PostMapping(value = "/upload", consumes = "text/csv")
  public ResponseEntity<?> upload(@RequestBody String csvData) {
    return ResponseEntity.status(HttpStatus.CREATED).body(brokerTransactionService.addTransactionsFromCsv(csvData, BrokerTransactionService.BrokerName.Degiro));
  }

  /** The executions at the broker, oldest first; only one ISIN with {@code isin}. */
  @GetMapping
  public List<BrokerTransactionService.View> list(@RequestParam(required = false) String isin) {
    return brokerTransactionService.list(isin);
  }

  /** One execution taken out (e.g. one imported twice): the positions are worked out again from the rest. */
  @DeleteMapping("/{id:\\d+}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    brokerTransactionService.delete(id);
    return ResponseEntity.noContent().build();
  }
}
