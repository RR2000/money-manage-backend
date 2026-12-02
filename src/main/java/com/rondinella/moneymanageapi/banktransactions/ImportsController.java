package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaImport;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Bank statements merged into an account: by default only a dry run (what is there, what is missing, what cannot be
 * told); with {@code dryRun=false} the missing rows are added, nothing else changes. A Revolut statement (CSV), or
 * Intesa Sanpaolo quarterly statements (PDF, each checked against the bank's totals and balances first).
 */
@RestController
@RequestMapping(path = "/api/imports", produces = "application/json")
public class ImportsController {

  private final RevolutMergeImport merge;
  private final IntesaImport intesa;

  public ImportsController(RevolutMergeImport merge, IntesaImport intesa) {
    this.merge = merge;
    this.intesa = intesa;
  }

  @PostMapping(value = "/revolut/merge", consumes = "multipart/form-data")
  public RevolutMergeImport.Result revolutMerge(@RequestParam MultipartFile file,
                                                @RequestParam(required = false) String accountId,
                                                @RequestParam(required = false) String account,
                                                @RequestParam(required = false) String newAccount,
                                                @RequestParam(required = false) String product,
                                                @RequestParam(defaultValue = "true") boolean dryRun) {
    // the account by the id of its page, or by its name
    String id = accountId != null && !accountId.isBlank() ? accountId
        : account != null && !account.isBlank() ? AccountPages.idOf(account.strip()) : null;
    return merge.merge(file, id, newAccount, product, dryRun);
  }

  /**
   * Intesa Sanpaolo statements (PDF): the account by {@code accountId} or {@code account} (name), or a new one
   * {@code newAccount}; the XME Salvadanaio into {@code salvadanaioAccount} (default "Intesa Salvadanaio"; the one
   * with that name, else a new one).
   */
  @PostMapping(value = "/intesa/statements", consumes = "multipart/form-data")
  public IntesaImport.Result intesaStatements(@RequestParam("files") List<MultipartFile> files,
                                              @RequestParam(required = false) String accountId,
                                              @RequestParam(required = false) String account,
                                              @RequestParam(required = false) String newAccount,
                                              @RequestParam(required = false) String salvadanaioAccount,
                                              @RequestParam(defaultValue = "true") boolean dryRun) {
    String id = accountId != null && !accountId.isBlank() ? accountId
        : account != null && !account.isBlank() ? AccountPages.idOf(account.strip()) : null;
    return intesa.importStatements(files, id, newAccount, salvadanaioAccount, dryRun);
  }
}
