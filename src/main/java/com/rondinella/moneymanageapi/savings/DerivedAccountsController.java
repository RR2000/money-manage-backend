package com.rondinella.moneymanageapi.savings;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Derived savings accounts ({@link DerivedAccounts}): a savings pocket rebuilt from the transfers of a bank account.
 * <ul>
 *   <li>GET: every one with its balance, transfers found and estimated interest;</li>
 *   <li>POST: a new one ({@code name}, {@code sourceAccount}, {@code patterns}, optional {@code annualRate} in % and
 *   {@code openingBalance} with {@code openingDate}); PUT /{id} changes it, DELETE /{id} removes it with its rows;</li>
 *   <li>POST /{id}/balance {@code {day, balance}}: the real balance at the end of a day (today if none), a correction is
 *   added on that day; DELETE /{id}/balance/{balanceId} removes one.</li>
 * </ul>
 * Errors with a code: DERIVED_NAME, DERIVED_NAME_TAKEN (409), DERIVED_SOURCE, DERIVED_PATTERNS, DERIVED_RATE,
 * DERIVED_OPENING, DERIVED_BALANCE, DERIVED_BALANCE_DAY, DERIVED_TOO_MANY.
 */
@RestController
@RequestMapping(path = "/api/derived-accounts", produces = "application/json")
public class DerivedAccountsController {

  private final DerivedAccounts derived;

  public DerivedAccountsController(DerivedAccounts derived) {
    this.derived = derived;
  }

  @GetMapping
  public List<DerivedAccounts.View> list() {
    return derived.list();
  }

  @PostMapping
  public ResponseEntity<DerivedAccounts.View> create(@RequestBody DerivedAccounts.Request request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(derived.create(request));
  }

  @PutMapping("/{id}")
  public DerivedAccounts.View update(@PathVariable long id, @RequestBody DerivedAccounts.Request request) {
    return derived.update(id, request);
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    derived.delete(id);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/balance")
  public DerivedAccounts.View setBalance(@PathVariable long id, @RequestBody DerivedAccounts.BalanceRequest request) {
    return derived.setBalance(id, request);
  }

  @DeleteMapping("/{id}/balance/{balanceId}")
  public DerivedAccounts.View deleteBalance(@PathVariable long id, @PathVariable long balanceId) {
    return derived.deleteBalance(id, balanceId);
  }
}
