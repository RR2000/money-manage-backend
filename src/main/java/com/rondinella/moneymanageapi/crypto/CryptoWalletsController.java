package com.rondinella.moneymanageapi.crypto;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Watch-only wallets: the list with their last balances, a wallet more or less, and every wallet read now. */
@RestController
@RequestMapping(path = "/api/crypto/wallets", produces = "application/json")
public class CryptoWalletsController {

  private final CryptoWallets wallets;

  public CryptoWalletsController(CryptoWallets wallets) {
    this.wallets = wallets;
  }

  @GetMapping
  public CryptoWallets.Wallets list() {
    return wallets.list(CryptoWallets.today());
  }

  @PostMapping
  public ResponseEntity<CryptoWallets.WalletView> add(@RequestBody(required = false) CryptoWallets.WalletRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(wallets.add(request));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(@PathVariable long id) {
    wallets.delete(id);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/refresh")
  public CryptoWallets.Wallets refresh() {
    return wallets.refreshNow();
  }
}
