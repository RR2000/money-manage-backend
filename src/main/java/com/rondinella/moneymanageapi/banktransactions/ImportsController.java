package com.rondinella.moneymanageapi.banktransactions;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * A Revolut statement merged into an account that is there: by default only a dry run (what is there, what is missing,
 * what cannot be told); with {@code dryRun=false} the missing rows are added, nothing else changes.
 */
@RestController
@RequestMapping(path = "/api/imports", produces = "application/json")
public class ImportsController {

  private final RevolutMergeImport merge;

  public ImportsController(RevolutMergeImport merge) {
    this.merge = merge;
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
}
