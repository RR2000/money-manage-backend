package com.rondinella.moneymanageapi.salary;

import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

/** Payslips and tax certificates told by the markers their readers check ({@link PayslipPdf#is}, {@link TaxCertificatePdf#is}). */
public final class SalaryDetectors {

  private SalaryDetectors() {
  }

  @Component
  public static class Payslips implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.PAYSLIP;
    }

    @Override
    public int detect(FileSample file) {
      return PayslipPdf.is(file.pdfText()) ? SURE : NONE;
    }
  }

  /** a certificate, unless it is a payslip (the import reads a payslip first) */
  @Component
  public static class Certificates implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.TAX_CERTIFICATE;
    }

    @Override
    public int detect(FileSample file) {
      String text = file.pdfText();
      return TaxCertificatePdf.is(text) && !PayslipPdf.is(text) ? SURE : NONE;
    }
  }
}
