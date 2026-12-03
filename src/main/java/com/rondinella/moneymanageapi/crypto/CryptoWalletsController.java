package com.rondinella.moneymanageapi.crypto;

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

/**
 * Watch-only wallets: the list with their last balances and the tokens of their history, a wallet more or less, every
 * wallet read now, the history read now, the user's say on a token.
 */
@RestController
@RequestMapping(path = "/api/crypto/wallets", produces = "application/json")
public class CryptoWalletsController {

  private final CryptoWallets wallets;
  private final Crypto crypto;
  private final CryptoAddresses addresses;

  public CryptoWalletsController(CryptoWallets wallets, Crypto crypto, CryptoAddresses addresses) {
    this.wallets = wallets;
    this.crypto = crypto;
    this.addresses = addresses;
  }

  /** the transfers of the wallets with their counterparties (filters: days, counterparty, transaction, asset) */
  @GetMapping("/transfers")
  public java.util.List<CryptoAddresses.TransferView> transfers(
      @org.springframework.web.bind.annotation.RequestParam(required = false) java.time.LocalDate from,
      @org.springframework.web.bind.annotation.RequestParam(required = false) java.time.LocalDate to,
      @org.springframework.web.bind.annotation.RequestParam(required = false) String counterparty,
      @org.springframework.web.bind.annotation.RequestParam(required = false) String hash,
      @org.springframework.web.bind.annotation.RequestParam(required = false) String asset) {
    return addresses.transfers(from, to, counterparty, hash, asset);
  }

  /** the counterparties not known yet looked up on the chain, {@code max} at a time (ask again while some are left) */
  @PostMapping("/addresses/check")
  public CryptoAddresses.Check checkAddresses(
      @org.springframework.web.bind.annotation.RequestParam(defaultValue = "100") int max) {
    return addresses.ensure(max);
  }

  /** what an address is: a wallet or a contract, and which */
  @GetMapping("/addresses/{address}")
  public CryptoAddresses.View address(@PathVariable String address,
                                      @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false") boolean refresh) {
    return addresses.view(address, refresh);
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

  /** what the user made on each token of the wallets, winners first, and the money in and out of the wallets */
  @GetMapping("/performance")
  public TokenPerformance.Result performance(
      @org.springframework.web.bind.annotation.RequestParam(required = false) Boolean defi) {
    return crypto.walletPerformance(CryptoWallets.today(), defi);
  }

  /** the history of every wallet read now, in the background */
  @PostMapping("/history")
  public ResponseEntity<Void> history() {
    wallets.historyNow();
    return ResponseEntity.accepted().build();
  }

  /** the user's say on a token of the history: WHITELIST, SPAM, HIDDEN, or null for the server's verdict */
  @PutMapping("/tokens/{contract}")
  public CryptoWallets.TokenView choose(@PathVariable String contract,
                                        @RequestBody(required = false) CryptoWallets.TokenChoice body) {
    return wallets.choose(contract, body);
  }
}
