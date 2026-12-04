package com.rondinella.moneymanageapi.imports;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** The sample of a file and the history entry: what is never read, never kept as sent. */
class FileSampleTests {

  @Test
  void aZipThatInflatesTooMuchIsNotOpened() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
      byte[] zeros = new byte[1024 * 1024];
      for (int i = 0; i <= FileSample.MAX_XLSX_UNZIPPED / zeros.length; i++) {
        zip.write(zeros);
      }
      zip.closeEntry();
    }
    assertTrue(out.size() < 1024 * 1024, "small on the wire");
    try (FileSample sample = new FileSample("bomb.xlsx", out.toByteArray())) {
      assertTrue(sample.isZip());
      assertNull(sample.sheet());
      assertEquals(List.of(), sample.cellTexts(20));
    }
    try (FileSample sample = new FileSample("intesa.xlsx", ImportFiles.intesaXlsx(true))) {
      assertNotNull(sample.sheet(), "a real XLSX is read");
    }
  }

  @Test
  void theHistoryKeepsNoControlCharacterAndNoHalfCharacter() {
    ImportLogEntry e = ImportLog.entry("REVOLUT", List.of("a\u0000b\tc\r\nd.csv", "e.csv"), "x", 1, 0, 0, true,
        null);
    assertEquals("a b c d.csv\ne.csv", e.getFileNames());
    assertEquals(2, e.getFiles());
    String pair = "💰";
    assertEquals("ab", ImportLog.cut("ab" + pair, 3), "the pair is not split");
    assertEquals("ab" + pair, ImportLog.cut("ab" + pair + "c", 4));
    assertEquals("abc", ImportLog.cut("abcd", 3));
    assertNull(ImportLog.cut(null, 3));
  }
}
