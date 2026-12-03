package com.rondinella.moneymanageapi.taxes;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * The taxes on realised gains of the user who is logged in (see {@link Taxes}): the liabilities, the regime of every
 * source and the latent taxes; a source's regime; a liability paid or kept open by hand, or back to automatic.
 */
@RestController
@RequestMapping(path = "/api/taxes", produces = "application/json")
public class TaxesController {

  private final Taxes taxes;

  public TaxesController(Taxes taxes) {
    this.taxes = taxes;
  }

  private static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }

  @GetMapping
  public Taxes.Overview get() {
    return taxes.overview(today());
  }

  /** which crypto disposals count as taxable, and the class of each asset of the user */
  @GetMapping("/crypto-rule")
  public Taxes.CryptoRuleView cryptoRule() {
    return taxes.cryptoRuleView();
  }

  /** the crypto tax rule set by the user: {"cryptoToEmt": bool, "cryptoToOtherStable": bool} */
  @PutMapping("/crypto-rule")
  public Taxes.CryptoRuleView setCryptoRule(@RequestBody Taxes.CryptoRuleRequest request) {
    return taxes.setCryptoRule(request);
  }

  @PutMapping("/regimes/{source}")
  public Taxes.RegimeView setRegime(@PathVariable String source, @RequestBody Taxes.RegimeRequest request) {
    return taxes.setRegime(source, request);
  }

  @PutMapping("/liabilities/{year}/{category}")
  public Taxes.Overview setLiability(@PathVariable int year, @PathVariable String category,
                                     @RequestBody Taxes.LiabilityRequest request) {
    taxes.setLiability(year, category, request, today());
    return taxes.overview(today());
  }

  @DeleteMapping("/liabilities/{year}/{category}")
  public ResponseEntity<Taxes.Overview> resetLiability(@PathVariable int year, @PathVariable String category) {
    taxes.resetLiability(year, category, today());
    return ResponseEntity.ok(taxes.overview(today()));
  }
}
