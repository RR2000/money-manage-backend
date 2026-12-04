package com.rondinella.moneymanageapi.banktransactions.hype;

import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.util.List;

/** Hype PDFs told by the markers of their first page ({@link HypeStatement#detect}), in the format the parser reads. */
public final class HypeDetectors {

  private HypeDetectors() {
  }

  static AccountGuess account(List<String> accounts) {
    return AccountGuess.containing(accounts, "hype", List.of(), "Hype");
  }

  @Component
  public static class Yearly implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.HYPE_YEARLY;
    }

    @Override
    public int detect(FileSample file) {
      return HypeStatement.detect(file.pdfPage1()) == HypeStatement.Format.YEARLY ? SURE : NONE;
    }

    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      return HypeDetectors.account(accounts);
    }
  }

  @Component
  public static class MovementsList implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.HYPE_LIST;
    }

    @Override
    public int detect(FileSample file) {
      return HypeStatement.detect(file.pdfPage1()) == HypeStatement.Format.MOVEMENTS ? SURE : NONE;
    }

    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      return HypeDetectors.account(accounts);
    }
  }
}
