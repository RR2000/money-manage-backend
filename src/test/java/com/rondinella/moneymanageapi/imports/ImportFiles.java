package com.rondinella.moneymanageapi.imports;

import com.rondinella.moneymanageapi.banktransactions.hype.HypeStatementTests;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs;
import com.rondinella.moneymanageapi.brokertransactions.DegiroFiles;
import com.rondinella.moneymanageapi.crypto.CryptoModelTests;
import com.rondinella.moneymanageapi.pension.PensionStatementFixtures;
import com.rondinella.moneymanageapi.salary.PayslipFixtures;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Made-up files of every kind the upload page takes, written here or by the fixtures of each parser's tests: CSV
 * strings, PDFs drawn with PDFBox, an XLSX made with POI. No real data.
 */
public final class ImportFiles {

  private ImportFiles() {
  }

  public static final String REVOLUT = String.join("\n",
      "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance",
      "CARD_PAYMENT,Current,2026-03-01 10:00:00,2026-03-02 09:00:00,Negozio Esempio,-12.50,0.00,EUR,COMPLETED,100.00",
      "TOPUP,Current,2026-03-03 10:00:00,2026-03-03 10:01:00,Ricarica Esempio,50.00,0.00,EUR,COMPLETED,150.00");

  public static final String REVOLUT_SAVINGS = String.join("\n",
      "﻿Date,Description,Gross Interest Rate Earned,Money in,Money out,Balance",
      "\"Jul 8, 2025\",Deposit to 'Savings Esempio',,\"€1,500.00\",,\"€1,500.00\"",
      "\"Jul 9, 2025\",\"Net Interest Paid to 'Savings Esempio' for Jul 9, 2025\",1.50%,€0.05,,\"€1,500.05\"");

  /** a Revolut statement with one section only: a pocket */
  public static final String REVOLUT_BILLS = String.join("\n",
      "Current Accounts Summaries,,,,,,,",
      "Bills (EUR),,,,,,,",
      "---------,,,,,,,",
      "Current Accounts Transaction Statements,,,,,,,",
      "Bills (EUR),,,,,,,",
      "Transaction statement,,,,,,,",
      "Date,Description,Category,Money in/out,Balance,Tax withheld,Other taxes,Fees",
      "\"Dec 28, 2023\",To pocket EUR Bills from EUR,Transfers,€450.00,€450.00,€0.00,€0.00,€0.00",
      "\"Jan 5, 2024\",Pagamento Esempio,Transfers,-€100.00,€350.00,€0.00,€0.00,€0.00");

  /** the crypto part of a Revolut statement only */
  public static final String REVOLUT_CRYPTO = String.join("\n",
      "Crypto Transaction Statements,,,,,,,,,",
      "Transaction statement (only acquisitions),,,,,,,,,",
      "Purchase date,Description & symbol,Units purchased,Unit price,Purchase value,Fees,,,,",
      "31.08.26,AAA,0.5,€2.00,€1.00,€0.00,,,,");

  /** a whole Revolut statement: an account section and the crypto sections, two imports in one file */
  public static final String REVOLUT_WITH_CRYPTO = CryptoModelTests.STATEMENT;

  public static final String BINANCE = String.join("\n",
      "\"User ID\",\"Time\",\"Account\",\"Operation\",\"Coin\",\"Change\",\"Remark\"",
      "\"10000001\",\"2026-01-02 10:00:00\",\"Spot\",\"Deposit\",\"EUR\",\"100\",\"\"");

  public static final String DEGIRO_PORTFOLIO = "Product,Symbol/ISIN,Amount,Closing,Local value,,Value in EUR\n"
      + "ETF FINTO MONDO,IE0000000011,4,80.00,EUR 320.00,,320.00\n";

  public static final String UNICREDIT = "Data Registrazione;Data Valuta;Descrizione;Importo (EUR)\n"
      + "2026-01-05 00:00:00;2026-01-05;PAGAMENTO ESEMPIO;-12.50\n"
      + "2026-01-07 00:00:00;2026-01-07;BONIFICO ESEMPIO;100.00\n";

  public static final String PRICES = "Data;Prezzo\n01/01/2026;70,5\n2026-02-01;71\n";

  /** an Intesa Sanpaolo XLSX: the movements from row 20, the bank's name above them when {@code named} */
  public static byte[] intesaXlsx(boolean named) throws Exception {
    try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      Sheet sheet = wb.createSheet("Movimenti");
      sheet.createRow(0).createCell(0).setCellValue(named ? "Intesa Sanpaolo - Lista movimenti" : "Lista movimenti");
      Row head = sheet.createRow(18);
      String[] titles = {"Data", "Operazione", "Dettagli", "Conto o carta", "Contabilizzazione", "Categoria", "Valuta",
          "Importo"};
      for (int i = 0; i < titles.length; i++) {
        head.createCell(i).setCellValue(titles[i]);
      }
      CellStyle day = wb.createCellStyle();
      day.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("dd/mm/yyyy"));
      Object[][] rows = {{LocalDate.of(2026, 1, 5), "PAGAMENTO ESEMPIO", -12.5}, {LocalDate.of(2026, 1, 9),
          "ACCREDITO ESEMPIO", 40.0}};
      for (int i = 0; i < rows.length; i++) {
        Row r = sheet.createRow(19 + i);
        Cell c = r.createCell(0);
        c.setCellValue((LocalDate) rows[i][0]);
        c.setCellStyle(day);
        r.createCell(1).setCellValue((String) rows[i][1]);
        r.createCell(3).setCellValue("Conto Esempio");
        r.createCell(6).setCellValue("EUR");
        r.createCell(7).setCellValue((Double) rows[i][2]);
      }
      wb.write(out);
      return out.toByteArray();
    }
  }

  public static byte[] intesaPdf(IntesaPdfs.Style style) throws Exception {
    return IntesaPdfs.statement(style, LocalDate.of(2024, 9, 30),
        IntesaPdfs.Sec.of("1000.00", IntesaPdfs.mov("2024-10-02", "-12.50", "Pagamento POS", "PRESSO BAR ESEMPIO")),
        null);
  }

  public static byte[] png() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
    return out.toByteArray();
  }

  private static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  /** one file of every kind, by file name, and the kind it is (null: unknown) */
  public record Sample(String name, byte[] bytes, ImportKind kind) {
  }

  public static List<Sample> everyKind() throws Exception {
    Map<String, Sample> out = new LinkedHashMap<>();
    add(out, "revolut.csv", utf8(REVOLUT), ImportKind.REVOLUT);
    add(out, "savings.csv", utf8(REVOLUT_SAVINGS), ImportKind.REVOLUT_SAVINGS);
    add(out, "crypto.csv", utf8(REVOLUT_CRYPTO), ImportKind.REVOLUT_CRYPTO);
    add(out, "binance.csv", utf8(BINANCE), ImportKind.BINANCE);
    add(out, "Transactions.csv", utf8(DegiroFiles.TRANSACTIONS_IT), ImportKind.DEGIRO_TRANSACTIONS);
    add(out, "Transactions-en.csv", utf8(DegiroFiles.TRANSACTIONS_EN), ImportKind.DEGIRO_TRANSACTIONS);
    add(out, "Transactions-semicolon.csv", utf8(DegiroFiles.TRANSACTIONS_EN.replace(",", ";")),
        ImportKind.DEGIRO_TRANSACTIONS);
    add(out, "Portfolio.csv", utf8(DEGIRO_PORTFOLIO), ImportKind.DEGIRO_PORTFOLIO);
    add(out, "Account.csv", utf8(DegiroFiles.ACCOUNT_IT), ImportKind.DEGIRO_CASH);
    add(out, "Account-en.csv", utf8("﻿" + DegiroFiles.ACCOUNT_EN), ImportKind.DEGIRO_CASH);
    add(out, "unicredit.csv", utf8(UNICREDIT), ImportKind.UNICREDIT);
    add(out, "intesa.xlsx", intesaXlsx(true), ImportKind.INTESA_XLSX);
    add(out, "intesa-text.pdf", intesaPdf(IntesaPdfs.Style.TEXT), ImportKind.INTESA_PDF);
    add(out, "intesa-images.pdf", intesaPdf(IntesaPdfs.Style.IMAGES), ImportKind.INTESA_PDF);
    add(out, "intesa-private.pdf", intesaPdf(IntesaPdfs.Style.PRIVATE), ImportKind.INTESA_PDF);
    add(out, "hype-2020.pdf", HypeStatementTests.pdf(List.of(HypeStatementTests.PAGE_1, HypeStatementTests.PAGE_2)),
        ImportKind.HYPE_YEARLY);
    add(out, "hype-list.pdf", HypeStatementTests.pdf(List.of(HypeStatementTests.LIST_1, HypeStatementTests.LIST_2)),
        ImportKind.HYPE_LIST);
    add(out, "payslip.pdf", PayslipFixtures.march(), ImportKind.PAYSLIP);
    add(out, "cu.pdf", PayslipFixtures.certificate2025(), ImportKind.TAX_CERTIFICATE);
    add(out, "pension-2022.pdf", PensionStatementFixtures.statement2022(), ImportKind.PENSION_FUND_STATEMENT);
    add(out, "prices.csv", utf8(PRICES), ImportKind.PRICES);
    add(out, "notes.txt", utf8("hello world\nthis is not an export\n"), null);
    add(out, "photo.png", png(), null);
    add(out, "letter.pdf", HypeStatementTests.pdf(List.of(List.of("Gentile cliente,", "una lettera qualsiasi"))), null);
    return List.copyOf(out.values());
  }

  private static void add(Map<String, Sample> out, String name, byte[] bytes, ImportKind kind) {
    out.put(name, new Sample(name, bytes, kind));
  }
}
