package com.rondinella.moneymanageapi.categories;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** The fixed costs of the user who is logged in, over the last {@code months} complete months (1 to 36), see {@link FixedCosts}. */
@RestController
@RequestMapping(path = "/api/fixed-costs", produces = "application/json")
public class FixedCostsController {

  private final FixedCosts fixedCosts;
  private final RecurringPayments recurring;

  public FixedCostsController(FixedCosts fixedCosts, RecurringPayments recurring) {
    this.fixedCosts = fixedCosts;
    this.recurring = recurring;
  }

  /** recurring payments found in the movements, not yet among the fixed costs ({@link RecurringPayments}) */
  @GetMapping("/suggestions")
  public java.util.List<RecurringPayments.Suggestion> suggestions() {
    return recurring.suggestions(LocalDate.now(AccountPages.ZONE));
  }

  /** a suggestion not to show again ({@code key} and {@code accountId} of the suggestion) */
  @org.springframework.web.bind.annotation.PostMapping("/suggestions/ignore")
  public org.springframework.http.ResponseEntity<Void> ignore(
      @org.springframework.web.bind.annotation.RequestBody RecurringPayments.IgnoreRequest request) {
    recurring.ignore(request);
    return org.springframework.http.ResponseEntity.noContent().build();
  }

  /** every ignored suggestion shown again; answers how many */
  @org.springframework.web.bind.annotation.DeleteMapping("/suggestions/ignore")
  public java.util.Map<String, Integer> unignore() {
    return java.util.Map.of("restored", recurring.unignoreAll());
  }

  /**
   * A fixed cost from a suggestion or from one movement: a fixed category (new or existing) with a rule for money
   * out; the movements the rule matches without a category get it.
   */
  @org.springframework.web.bind.annotation.PostMapping("/accept")
  public org.springframework.http.ResponseEntity<RecurringPayments.Accepted> accept(
      @org.springframework.web.bind.annotation.RequestBody RecurringPayments.AcceptRequest request) {
    return org.springframework.http.ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
        .body(recurring.accept(request));
  }

  @GetMapping
  public FixedCosts.Answer get(@RequestParam(defaultValue = "12") int months) {
    return fixedCosts.of(LocalDate.now(AccountPages.ZONE), months);
  }
}
