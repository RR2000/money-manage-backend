package com.rondinella.moneymanageapi.pension;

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

/** Pension funds: the list with values, a fund more, changed or less, and its rows of one source replaced. */
@RestController
@RequestMapping(path = "/api/pension-funds", produces = "application/json")
public class PensionFundsController {

  private final PensionFunds funds;

  public PensionFundsController(PensionFunds funds) {
    this.funds = funds;
  }

  @GetMapping
  public List<PensionFunds.View> list() {
    return funds.list();
  }

  @PostMapping
  public ResponseEntity<PensionFunds.View> create(@RequestBody(required = false) PensionFunds.FundRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(funds.create(request));
  }

  @PutMapping("/{id}")
  public PensionFunds.View update(@PathVariable long id, @RequestBody(required = false) PensionFunds.FundRequest request) {
    return funds.update(id, request);
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    funds.delete(id);
    return ResponseEntity.noContent().build();
  }

  @PutMapping("/{id}/values")
  public PensionFunds.View values(@PathVariable long id,
                                  @RequestBody(required = false) PensionFunds.ValuesRequest request) {
    return funds.replaceValues(id, request);
  }
}
