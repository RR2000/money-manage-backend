package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionService.BankName;
import com.rondinella.moneymanageapi.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;

@RestController
@RequestMapping(path = "/api/banks/transactions", produces = "application/json")
public class BankTransactionsController {

  private final BankTransactionService bankTransactionService;

  public BankTransactionsController(BankTransactionService bankTransactionService) {
    this.bankTransactionService = bankTransactionService;
  }

  /** Today's balance of the account, in the body: an amount in the URL would end up in the access logs. */
  public record TodayBalance(BigDecimal amountToday) {
  }

  @PostMapping("/accounts/{accountName}/balance")
  public ResponseEntity<?> computeCumulativeAmount(@PathVariable String accountName, @RequestBody TodayBalance body) {
    if (body == null || body.amountToday() == null) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "AMOUNT_REQUIRED", "amountToday is required");
    }
    return new ResponseEntity<>(bankTransactionService.computeCumulativeAmount(accountName, body.amountToday()), HttpStatus.OK);
  }

  @GetMapping("/accounts")
  public ResponseEntity<?> getAllAccounts() {
    return ResponseEntity.status(HttpStatus.OK).body(bankTransactionService.findAllAccounts());
  }

  /**
   * The movements of a bank's file added (201, the rows saved); with {@code dryRun=true} only what would be written
   * (200, {@link BankTransactionService.UploadPreview}), nothing saved.
   */
  @PostMapping(value = "/{bankName}/upload", consumes = "multipart/form-data")
  public ResponseEntity<?> uploadTransactions(@RequestParam MultipartFile multipartFile, @PathVariable BankName bankName,
                                              @RequestParam(defaultValue = "false") boolean dryRun) {
    if (dryRun) {
      return ResponseEntity.ok(bankTransactionService.previewFromMultipartFile(multipartFile, bankName));
    }
    return ResponseEntity.status(HttpStatus.CREATED).body(bankTransactionService.addTransactionsFromMultipartFile(multipartFile, bankName));
  }
}
