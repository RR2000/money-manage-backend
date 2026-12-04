package com.rondinella.moneymanageapi.crypto;

import com.opencsv.CSVReader;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.io.StringReader;

/** The files of the crypto importers, told by the importers' own reading. */
public final class CryptoDetectors {

  private CryptoDetectors() {
  }

  /**
   * Revolut's crypto statement: a section title {@link RevolutCryptoImporter#SECTION} and crypto rows read under it
   * (a savings statement has such a title for its interest, but no crypto row).
   */
  @Component
  public static class Revolut implements ImportDetector {

    private final RevolutCryptoImporter importer;

    public Revolut(RevolutCryptoImporter importer) {
      this.importer = importer;
    }

    @Override
    public ImportKind kind() {
      return ImportKind.REVOLUT_CRYPTO;
    }

    @Override
    public int detect(FileSample file) {
      String text = file.text();
      if (!text.contains(RevolutCryptoImporter.SECTION)) {
        return NONE;
      }
      try {
        return importer.read(text).isEmpty() ? NONE : SURE;
      } catch (RuntimeException e) {
        return NONE;
      }
    }
  }

  /** Binance's transaction history: its header ({@link BinanceCryptoImporter#isHeader}) */
  @Component
  public static class Binance implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.BINANCE;
    }

    @Override
    public int detect(FileSample file) {
      String first = file.firstLine();
      if (first.isBlank()) {
        return NONE;
      }
      try (CSVReader reader = new CSVReader(new StringReader(first))) {
        return BinanceCryptoImporter.isHeader(reader.readNext()) ? SURE : NONE;
      } catch (Exception e) {
        return NONE;
      }
    }
  }
}
