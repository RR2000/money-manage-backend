package com.rondinella.moneymanageapi.imports;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * What the detectors look at in a file, each part read once and only when a detector asks for it: the name and the
 * bytes; a text file decoded as UTF-8 without its byte order mark, and its lines; the text of the first
 * {@link #PDF_PAGES} pages of a PDF (sorted by position, as the parsers read it); the first sheet of an XLSX. Anything
 * that cannot be read is empty, never an error. {@link #shared} keeps what one detector worked out for the others.
 */
public final class FileSample implements AutoCloseable {

  public static final int PDF_PAGES = 3;
  /**
   * The most an XLSX may hold once unzipped to be opened: a bank's list of movements is far below it, a zip bomb far
   * above (a few MB that inflate to GB would fill the memory before a cell is read).
   */
  public static final long MAX_XLSX_UNZIPPED = 16L * 1024 * 1024;
  private static final int BINARY_PROBE = 8192;

  private final String name;
  private final byte[] bytes;
  private String text;
  private List<String> lines;
  private List<String> pdfPages;
  private Workbook workbook;
  private boolean workbookRead;
  private final Map<String, Object> shared = new HashMap<>();

  public FileSample(String name, byte[] bytes) {
    this.name = name == null ? "" : name;
    this.bytes = bytes == null ? new byte[0] : bytes;
  }

  public String name() {
    return name;
  }

  public byte[] bytes() {
    return bytes;
  }

  public boolean isPdf() {
    return startsWith("%PDF-".getBytes(StandardCharsets.US_ASCII));
  }

  /** a zip: an XLSX, among others */
  public boolean isZip() {
    return startsWith(new byte[] {'P', 'K', 3, 4});
  }

  private boolean startsWith(byte[] magic) {
    if (bytes.length < magic.length) {
      return false;
    }
    for (int i = 0; i < magic.length; i++) {
      if (bytes[i] != magic[i]) {
        return false;
      }
    }
    return true;
  }

  /** the file as text (UTF-8, no BOM); empty for a PDF, a zip or a binary file (a NUL byte at the start) */
  public String text() {
    if (text == null) {
      boolean binary = isPdf() || isZip();
      for (int i = 0; i < Math.min(bytes.length, BINARY_PROBE) && !binary; i++) {
        binary = bytes[i] == 0;
      }
      String t = binary ? "" : new String(bytes, StandardCharsets.UTF_8);
      text = t.startsWith("﻿") ? t.substring(1) : t;
    }
    return text;
  }

  /** the lines of the text, the line ends taken off */
  public List<String> lines() {
    if (lines == null) {
      lines = text().isEmpty() ? List.of() : List.of(text().split("\\r?\\n", -1));
    }
    return lines;
  }

  /** the first {@code max} lines that are not blank */
  public List<String> head(int max) {
    List<String> out = new ArrayList<>();
    for (String l : lines()) {
      if (out.size() >= max) {
        break;
      }
      if (!l.isBlank()) {
        out.add(l);
      }
    }
    return out;
  }

  /** the first {@code max} lines as one text, for the parsers that read a whole file */
  public String headText(int max) {
    return String.join("\n", lines().subList(0, Math.min(max, lines().size())));
  }

  public String firstLine() {
    List<String> h = head(1);
    return h.isEmpty() ? "" : h.getFirst();
  }

  /** the text of the first {@link #PDF_PAGES} pages; empty when not a PDF or not readable */
  public List<String> pdfPages() {
    if (pdfPages == null) {
      List<String> pages = new ArrayList<>();
      if (isPdf()) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
          PDFTextStripper stripper = new PDFTextStripper();
          stripper.setSortByPosition(true);
          for (int p = 1; p <= Math.min(PDF_PAGES, doc.getNumberOfPages()); p++) {
            stripper.setStartPage(p);
            stripper.setEndPage(p);
            pages.add(stripper.getText(doc));
          }
        } catch (Exception | LinkageError | StackOverflowError e) {
          pages.clear();
        }
      }
      pdfPages = List.copyOf(pages);
    }
    return pdfPages;
  }

  /** the text of the first page, empty when there is none */
  public String pdfPage1() {
    return pdfPages().isEmpty() ? "" : pdfPages().getFirst();
  }

  /** the text of the pages read, one after the other */
  public String pdfText() {
    return String.join("\n", pdfPages());
  }

  /** the first sheet of an XLSX; null when the file is not one */
  public Sheet sheet() {
    if (!workbookRead) {
      workbookRead = true;
      if (isZip() && unzippedAtMost(MAX_XLSX_UNZIPPED)) {
        try {
          workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes));
        } catch (Exception | LinkageError | StackOverflowError e) {
          workbook = null;
        }
      }
    }
    return workbook == null || workbook.getNumberOfSheets() == 0 ? null : workbook.getSheetAt(0);
  }

  /** the zip inflated, nothing kept: true when all its entries together are at most {@code max} bytes */
  private boolean unzippedAtMost(long max) {
    byte[] buffer = new byte[8192];
    long total = 0;
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
        for (int n = zip.read(buffer); n > 0; n = zip.read(buffer)) {
          total += n;
          if (total > max) {
            return false;
          }
        }
      }
      return true;
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  private static final DataFormatter CELLS = new DataFormatter();

  /** the text of the cells of the first {@code rows} rows of the first sheet, as shown (empty: not an XLSX) */
  public List<String> cellTexts(int rows) {
    Sheet sheet = sheet();
    List<String> out = new ArrayList<>();
    if (sheet == null) {
      return out;
    }
    for (int r = 0; r <= Math.min(rows - 1, sheet.getLastRowNum()); r++) {
      Row row = sheet.getRow(r);
      if (row == null) {
        continue;
      }
      row.forEach(c -> {
        String t = CELLS.formatCellValue(c);
        if (!t.isBlank()) {
          out.add(t);
        }
      });
    }
    return out;
  }

  /** a value worked out once and shared by the detectors (e.g. the rows of a parser) */
  @SuppressWarnings("unchecked")
  public <T> T shared(String key, Supplier<T> compute) {
    if (!shared.containsKey(key)) {
      T value;
      try {
        value = compute.get();
      } catch (RuntimeException e) {
        value = null;
      }
      shared.put(key, value);
    }
    return (T) shared.get(key);
  }

  @Override
  public void close() {
    if (workbook != null) {
      try {
        workbook.close();
      } catch (Exception e) {
        // nothing was written: the bytes stay in memory
      }
      workbook = null;
    }
  }
}
