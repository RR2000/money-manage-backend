package com.rondinella.moneymanageapi.transfers;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Transfers between the user's own accounts and to brokers: how many, the names recognised as his, his rules; find
 * them again; a rule more or less; the choice on one movement.
 */
@RestController
@RequestMapping(path = "/api", produces = "application/json")
public class TransfersController {

  private final Transfers transfers;

  public TransfersController(Transfers transfers) {
    this.transfers = transfers;
  }

  @GetMapping("/transfers")
  public Transfers.Overview overview() {
    return transfers.overview();
  }

  @PostMapping("/transfers/detect")
  public Transfers.Overview detect() {
    return transfers.detect();
  }

  @PostMapping("/transfers/rules")
  public Transfers.Overview addRule(@RequestBody(required = false) Transfers.RuleRequest request) {
    return transfers.addRule(request);
  }

  @DeleteMapping("/transfers/rules/{id}")
  public Transfers.Overview deleteRule(@PathVariable long id) {
    return transfers.deleteRule(id);
  }

  @PutMapping("/movements/{id}/transfer")
  public Transfers.MovementAnswer choose(@PathVariable long id,
                                         @RequestBody(required = false) Transfers.MovementRequest request) {
    return transfers.choose(id, request);
  }
}
