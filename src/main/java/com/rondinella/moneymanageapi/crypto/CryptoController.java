package com.rondinella.moneymanageapi.crypto;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;

/** The crypto of the user, and the file of an exchange merged in (a dry run unless {@code dryRun=false}). */
@RestController
@RequestMapping(path = "/api/crypto", produces = "application/json")
public class CryptoController {

  private final Crypto crypto;

  public CryptoController(Crypto crypto) {
    this.crypto = crypto;
  }

  @GetMapping
  public Crypto.Overview overview(@RequestParam(required = false) Boolean defi) {
    return crypto.overview(LocalDate.now(AccountPages.ZONE), defi);
  }

  @PostMapping(value = "/import", consumes = "multipart/form-data")
  public Crypto.ImportResult importFile(@RequestParam MultipartFile file, @RequestParam(required = false) String source,
                                        @RequestParam(defaultValue = "true") boolean dryRun) {
    return crypto.importFile(source, file, dryRun);
  }
}
