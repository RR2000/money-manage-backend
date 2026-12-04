package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.apache.poi.ss.usermodel.Sheet;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The bank files of {@link BankTransactionService} told by the reading of the import itself: the Unicredit header
 * ({@link BankTransactionService#unicreditHeader}) and the rows of an Intesa Sanpaolo XLSX
 * ({@link BankTransactionService#sanpaoloRow}). Degiro's account statement is told next to its parser (DegiroCsv).
 */
public final class BankFileDetectors {

  /** how many rows of an XLSX are looked at, from the first movement */
  static final int XLSX_ROWS = 30;

  private BankFileDetectors() {
  }

  @Component
  public static class Unicredit implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.UNICREDIT;
    }

    @Override
    public int detect(FileSample file) {
      return BankTransactionService.unicreditHeader(file.firstLine()) ? SURE : NONE;
    }

    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      return AccountGuess.fixed(BankTransactionMapper.UNICREDIT_ACCOUNT, accounts);
    }
  }

  /**
   * An XLSX whose rows from {@link BankTransactionService#SANPAOLO_FIRST_ROW} read as movements (none failing) is the
   * Intesa Sanpaolo layout; sure only when the cells above them name the bank (the import checks no header).
   */
  @Component
  public static class IntesaXlsx implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.INTESA_XLSX;
    }

    /** the movements of the first rows, null when a row cannot be read as one */
    static List<BankTransactionDto> rows(FileSample file) {
      return file.shared("intesa.xlsx.rows", () -> {
        Sheet sheet = file.sheet();
        if (sheet == null) {
          return null;
        }
        List<BankTransactionDto> out = new ArrayList<>();
        int last = Math.min(sheet.getLastRowNum(), BankTransactionService.SANPAOLO_FIRST_ROW + XLSX_ROWS);
        for (int i = BankTransactionService.SANPAOLO_FIRST_ROW; i <= last; i++) {
          BankTransactionDto dto = BankTransactionService.sanpaoloRow(sheet.getRow(i));
          if (dto != null) {
            out.add(dto);
          }
        }
        return out;
      });
    }

    @Override
    public int detect(FileSample file) {
      List<BankTransactionDto> rows = rows(file);
      if (rows == null || rows.isEmpty()) {
        return NONE;
      }
      boolean named = file.cellTexts(BankTransactionService.SANPAOLO_FIRST_ROW).stream()
          .map(t -> t.toLowerCase(Locale.ROOT)).anyMatch(t -> t.contains("intesa") || t.contains("sanpaolo"));
      return named ? SURE : LIKELY;
    }

    /** the account of the first movement, as the import names it */
    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      List<BankTransactionDto> rows = rows(file);
      return rows == null || rows.isEmpty() ? null : AccountGuess.fixed(rows.getFirst().getAccount(), accounts);
    }
  }
}
