package com.rondinella.moneymanageapi.imports;

/**
 * The files money can import, in the order of the upload menu, and the endpoint each one goes to.
 * <ul>
 *   <li>{@code needsAccount}: the rows go into a money account ({@code /detect} then says which one);</li>
 *   <li>{@code fixedAccount}: the importer picks the account itself (Degiro cash, Unicredit, Intesa XLSX);</li>
 *   <li>{@code checkFirst}: the endpoint has a dry run: {@code dryRun=true} on the same endpoint, or the endpoint
 *   {@code checkEndpoint} when it has one of its own;</li>
 *   <li>{@code multiple}: one request takes several files;</li>
 *   <li>{@code fileParam}: the multipart field of the file(s); null: the file is the body ({@code text/csv}).</li>
 * </ul>
 */
public enum ImportKind {
  REVOLUT("/api/imports/revolut/merge", null, "file", true, false, true, false, ".csv"),
  REVOLUT_SAVINGS("/api/imports/revolut/merge", null, "file", true, false, true, false, ".csv"),
  REVOLUT_CRYPTO("/api/crypto/import?source=REVOLUT", null, "file", false, false, true, false, ".csv"),
  BINANCE("/api/crypto/import?source=BINANCE", null, "file", false, false, true, false, ".csv"),
  DEGIRO_TRANSACTIONS("/api/brokers/transactions/upload", "/api/brokers/transactions/check", null, false, false, true,
      false, ".csv"),
  /** a check against the units in money: nothing is written */
  DEGIRO_PORTFOLIO("/api/brokers/transactions/reconcile", null, null, false, false, false, false, ".csv"),
  DEGIRO_CASH("/api/banks/transactions/Degiro/upload", null, "multipartFile", true, true, true, false, ".csv"),
  UNICREDIT("/api/banks/transactions/Unicredit/upload", null, "multipartFile", true, true, true, false, ".csv"),
  INTESA_XLSX("/api/banks/transactions/Sanpaolo/upload", null, "multipartFile", true, true, true, false, ".xlsx"),
  INTESA_PDF("/api/imports/intesa/statements", null, "files", true, false, true, true, ".pdf"),
  HYPE_YEARLY("/api/imports/hype/statements", null, "files", true, false, true, true, ".pdf"),
  HYPE_LIST("/api/imports/hype/statements", null, "files", true, false, true, true, ".pdf"),
  PAYSLIP("/api/salary/import", null, "files", false, false, true, true, ".pdf"),
  TAX_CERTIFICATE("/api/salary/import", null, "files", false, false, true, true, ".pdf"),
  /** the fund is the one named like the statement, or the only one ({@code fundId} to choose another) */
  PENSION_FUND_STATEMENT("/api/pension-funds/statements", null, "files", false, false, true, true, ".pdf"),
  /** the ISIN is always chosen by the user */
  PRICES("/api/instruments/{isin}/prices", null, null, false, false, true, false, ".csv");

  private final String endpoint;
  private final String checkEndpoint;
  private final String fileParam;
  private final boolean needsAccount;
  private final boolean fixedAccount;
  private final boolean checkFirst;
  private final boolean multiple;
  private final String accept;

  ImportKind(String endpoint, String checkEndpoint, String fileParam, boolean needsAccount, boolean fixedAccount,
             boolean checkFirst, boolean multiple, String accept) {
    this.endpoint = endpoint;
    this.checkEndpoint = checkEndpoint;
    this.fileParam = fileParam;
    this.needsAccount = needsAccount;
    this.fixedAccount = fixedAccount;
    this.checkFirst = checkFirst;
    this.multiple = multiple;
    this.accept = accept;
  }

  /** one kind as {@code GET /api/imports/kinds} lists it */
  public record View(ImportKind kind, String endpoint, boolean needsAccount, boolean fixedAccount, boolean checkFirst,
                     boolean multiple, String accept, String checkEndpoint, String fileParam) {
  }

  public View view() {
    return new View(this, endpoint, needsAccount, fixedAccount, checkFirst, multiple, accept, checkEndpoint, fileParam);
  }

  public boolean needsAccount() {
    return needsAccount;
  }

  public boolean fixedAccount() {
    return fixedAccount;
  }
}
