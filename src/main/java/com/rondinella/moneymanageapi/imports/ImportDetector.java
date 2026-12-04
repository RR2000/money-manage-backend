package com.rondinella.moneymanageapi.imports;

import java.util.List;

/**
 * Tells one {@link ImportKind} by the content of a file. One Spring bean per kind, next to the parser of that format,
 * using the parser's own headers and markers, so that a file the detector takes is a file the parser reads. A new
 * format only adds its kind and its detector.
 * <p>
 * A detector looks at the cheap sample of the file ({@link FileSample}: name, bytes, first lines of a text, text of
 * the first pages of a PDF, cells of an XLSX), never at the database, and never writes.
 */
public interface ImportDetector {

  /** no match */
  int NONE = 0;
  /** it could be this kind: the user confirms it */
  int WEAK = 1;
  /** the layout matches, without a marker of the bank */
  int LIKELY = 2;
  /** the headers or markers of the format are there */
  int SURE = 3;

  ImportKind kind();

  /** how strongly the file is this kind: {@link #NONE} to {@link #SURE} */
  int detect(FileSample file);

  /**
   * The account the file goes into, for the kinds that need one: guessed among the user's {@code accounts}. Only
   * called when the file is this kind. Null: no account.
   */
  default AccountGuess account(FileSample file, List<String> accounts) {
    return null;
  }
}
