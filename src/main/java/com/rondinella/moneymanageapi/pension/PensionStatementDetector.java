package com.rondinella.moneymanageapi.pension;

import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

/** A pension fund's yearly statement, told by the markers its reader checks ({@link PensionStatementPdf#is}). */
@Component
public class PensionStatementDetector implements ImportDetector {

  @Override
  public ImportKind kind() {
    return ImportKind.PENSION_FUND_STATEMENT;
  }

  @Override
  public int detect(FileSample file) {
    return PensionStatementPdf.is(file.pdfText()) ? SURE : NONE;
  }
}
