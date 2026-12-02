package com.rondinella.moneymanageapi.planned;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;

import java.time.LocalDate;

/**
 * The planned expenses of the user who is logged in ({@link PlannedExpenses}): GET all of them with the indexed amounts
 * and the totals, POST one, PUT /{id}, DELETE /{id}.
 */
@RestController
@RequestMapping(path = "/api/planned-expenses", produces = "application/json")
public class PlannedExpensesController {

  private final PlannedExpenses planned;

  public PlannedExpensesController(PlannedExpenses planned) {
    this.planned = planned;
  }

  private static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }

  @GetMapping
  public PlannedExpenses.Answer list() {
    return planned.list(today());
  }

  @PostMapping
  public ResponseEntity<PlannedExpenses.View> create(@RequestBody PlannedExpenses.Request request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(planned.create(request, today()));
  }

  @PutMapping("/{id}")
  public PlannedExpenses.View update(@PathVariable long id, @RequestBody PlannedExpenses.Request request) {
    return planned.update(id, request, today());
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    planned.delete(id);
    return ResponseEntity.noContent().build();
  }
}
