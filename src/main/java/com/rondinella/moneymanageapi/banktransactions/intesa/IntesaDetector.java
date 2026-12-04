package com.rondinella.moneymanageapi.banktransactions.intesa;

import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * An Intesa Sanpaolo quarterly statement (PDF): the labels {@link IntesaStatement} reads it by, in the text of its
 * first pages. A statement whose font maps its letters to private-use codes is decoded first, as {@link IntesaPdf}
 * does ({@link IntesaCodes#decodeText}); one whose amounts and titles are images still has the labels as text.
 */
@Component
public class IntesaDetector implements ImportDetector {

  @Override
  public ImportKind kind() {
    return ImportKind.INTESA_PDF;
  }

  @Override
  public int detect(FileSample file) {
    String text = file.pdfText();
    return !text.isBlank() && IntesaStatement.isStatement(IntesaCodes.decodeText(text)) ? SURE : NONE;
  }

  /** the accounts named after the bank, not the Salvadanaio (it has its own account) */
  @Override
  public AccountGuess account(FileSample file, List<String> accounts) {
    return AccountGuess.containing(accounts, "intesa", List.of("salvadanaio"), "Intesa");
  }
}
