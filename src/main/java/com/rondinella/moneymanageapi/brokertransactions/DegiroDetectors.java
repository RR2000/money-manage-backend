package com.rondinella.moneymanageapi.brokertransactions;

import com.rondinella.moneymanageapi.banktransactions.BankTransactionService;
import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * The three Degiro exports told by the column names their readers look for ({@link DegiroCsv#exports}), in any of
 * Degiro's languages, with "," or ";".
 */
public final class DegiroDetectors {

  /** the lines of the file read for its header (the header and a few rows) */
  static final int HEAD_LINES = 20;

  private DegiroDetectors() {
  }

  static Set<DegiroCsv.Export> exports(FileSample file) {
    Set<DegiroCsv.Export> exports = file.shared("degiro.exports",
        () -> file.text().isBlank() ? Set.of() : DegiroCsv.exports(file.headText(HEAD_LINES)));
    return exports == null ? Set.of() : exports;
  }

  @Component
  public static class Transactions implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.DEGIRO_TRANSACTIONS;
    }

    @Override
    public int detect(FileSample file) {
      return exports(file).contains(DegiroCsv.Export.TRANSACTIONS) ? SURE : NONE;
    }
  }

  @Component
  public static class Portfolio implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.DEGIRO_PORTFOLIO;
    }

    @Override
    public int detect(FileSample file) {
      return exports(file).contains(DegiroCsv.Export.PORTFOLIO) ? SURE : NONE;
    }
  }

  /** the account statement: its movements always go to the account "Degiro" (BankTransactionService) */
  @Component
  public static class Cash implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.DEGIRO_CASH;
    }

    @Override
    public int detect(FileSample file) {
      return exports(file).contains(DegiroCsv.Export.ACCOUNT) ? SURE : NONE;
    }

    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      return AccountGuess.fixed(BankTransactionService.DEGIRO_ACCOUNT, accounts);
    }
  }
}
