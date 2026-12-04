package com.rondinella.moneymanageapi.banktransactions;

import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvValidationException;
import com.rondinella.moneymanageapi.brokertransactions.DegiroCsv;
import com.rondinella.moneymanageapi.categories.Categorizer;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.common.Utils;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.*;

@Service
public class BankTransactionService {
  public enum BankName {
    Degiro,
    Revolut,
    Sanpaolo,
    Unicredit
  }

  final BankTransactionRepository bankTransactionRepository;
  final DailyBalanceRepository dailyBalanceRepository;
  final Categorizer categorizer;
  final ApplicationEventPublisher events;
  final ImportLog log;
  BankTransactionMapper bankTransactionMapper = BankTransactionMapper.INSTANCE;

  public BankTransactionService(BankTransactionRepository bankTransactionRepository,
                                DailyBalanceRepository dailyBalanceRepository, Categorizer categorizer,
                                ApplicationEventPublisher events, ImportLog log) {
    this.bankTransactionRepository = bankTransactionRepository;
    this.dailyBalanceRepository = dailyBalanceRepository;
    this.categorizer = categorizer;
    this.events = events;
    this.log = log;
  }

  public List<String> findAllAccounts() {
    return bankTransactionRepository.findDistinctAccounts();
  }

  /**
   * The balance after every movement, back from today's balance, and the balance of every day (daily_balance): the
   * days of the account are written again from scratch, so a day whose movements were deleted does not keep its old
   * balance. In one transaction. Then {@link AccountBalancesChanged}: the derived savings accounts that read this
   * account's transfers are rebuilt in the same transaction.
   */
  @Transactional
  public boolean computeCumulativeAmount(String account, BigDecimal todayMoney) {
    List<BankTransaction> bankTransactions = bankTransactionRepository.findTransactionByAccountOrderByDatetimeDescIdDesc(account);
    if (bankTransactions.isEmpty()) {
      dailyBalanceRepository.deleteAllOfAccount(account);
      events.publishEvent(new AccountBalancesChanged(account));
      return false;
    }

    BigDecimal cumulative = todayMoney;
    bankTransactions.get(0).setCumulativeAmount(cumulative);
    for (int i = 1; i < bankTransactions.size(); i++) {
      BankTransaction previous = bankTransactions.get(i - 1);
      BankTransaction bankTransaction = bankTransactions.get(i);
      cumulative = cumulative.subtract(previous.getAmount());
      bankTransaction.setCumulativeAmount(cumulative);
    }

    bankTransactionRepository.saveAllAndFlush(bankTransactions);

    // Populate daily balance snapshot table
    List<BankTransaction> ordered = bankTransactionRepository.findTransactionByAccountOrderByDatetimeAscIdAsc(account);
    Map<LocalDate, BigDecimal> dailyMap = new LinkedHashMap<>();
    for (BankTransaction tx : ordered) {
      LocalDate day = tx.getDatetime().toLocalDateTime().toLocalDate();
      dailyMap.put(day, tx.getCumulativeAmount());
    }
    List<DailyBalance> snapshots = new ArrayList<>();
    dailyMap.forEach((date, balance) -> snapshots.add(new DailyBalance(account, date, balance)));
    dailyBalanceRepository.deleteAllOfAccount(account);
    dailyBalanceRepository.saveAllAndFlush(snapshots);
    events.publishEvent(new AccountBalancesChanged(account));
    return true;
  }

  public Map<String, BigDecimal> getDailyDepositSum(String account, Timestamp startTimestamp, Timestamp endTimestamp) {
    List<Object[]> results = bankTransactionRepository.findDailyDepositSumByAccountAndDateRange(account, startTimestamp, endTimestamp);
    Map<String, BigDecimal> dailyDepositSumMap = new LinkedHashMap<>();
    BigDecimal sum = BigDecimal.ZERO;
    for (Object[] result : results) {
      String day = Utils.convertDateToString((java.util.Date) result[0]);
      sum = sum.add((BigDecimal) result[1]);
      dailyDepositSumMap.put(day, sum);
    }
    return dailyDepositSumMap;
  }

  /** Movements added by the server, the sample data (source MANUAL). See {@link #addTransactions(List, BankTransaction.Source)}. */
  public List<BankTransactionDto> addTransactions(List<BankTransactionDto> bankTransactionDto) {
    return addTransactions(bankTransactionDto, BankTransaction.Source.MANUAL);
  }

  /**
   * Adds movements without doubling what is already there. Movements are compared by account, moment and description,
   * counting them: if the list has n movements with the same three and the account already has m, the first min(n, m)
   * existing rows are updated (amount, fee, currency, as before the surrogate key) and only n - m are added. So the same
   * file imported twice gives the same rows, and two equal movements of the same day in one file are both kept (before,
   * the second overwrote the first). A row matched to a bank movement keeps its bank id and its category; the rows
   * added get the category of their rule (see {@link Categorizer}).
   */
  public List<BankTransactionDto> addTransactions(List<BankTransactionDto> bankTransactionDto, BankTransaction.Source source) {
    return write(plan(bankTransactionDto, source));
  }

  /** a movement of the file, and the row already there it is (null: a new one) */
  record Planned(BankTransaction incoming, BankTransaction there) {
  }

  /**
   * What {@link #addTransactions(List, BankTransaction.Source)} would do with the movements, nothing changed or saved:
   * for each one the row already there it updates, or none (it is added). In the order the rows are saved.
   */
  List<Planned> plan(List<BankTransactionDto> bankTransactionDto, BankTransaction.Source source) {
    List<BankTransaction> incoming = bankTransactionMapper.toEntity(bankTransactionDto);
    Map<String, List<BankTransaction>> byAccount = new LinkedHashMap<>();
    for (BankTransaction tx : incoming) {
      if (tx.getAccount() == null || tx.getDatetime() == null || tx.getDescription() == null) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "account, datetime and description are required");
      }
      tx.setId(null);
      tx.setExternalRef(null);
      tx.setSource(source);
      byAccount.computeIfAbsent(tx.getAccount(), a -> new ArrayList<>()).add(tx);
    }
    List<Planned> planned = new ArrayList<>();
    byAccount.forEach((account, txs) -> {
      Timestamp from = txs.stream().map(BankTransaction::getDatetime).min(Comparator.naturalOrder()).orElseThrow();
      Timestamp to = txs.stream().map(BankTransaction::getDatetime).max(Comparator.naturalOrder()).orElseThrow();
      Map<List<Object>, Deque<BankTransaction>> existing = new HashMap<>();
      for (BankTransaction row : bankTransactionRepository.findByAccountAndDatetimeBetweenOrderByIdAsc(account, from, to)) {
        existing.computeIfAbsent(key(row), k -> new ArrayDeque<>()).add(row);
      }
      for (BankTransaction tx : txs) {
        Deque<BankTransaction> same = existing.get(key(tx));
        planned.add(new Planned(tx, same == null ? null : same.poll()));
      }
    });
    return planned;
  }

  /** the plan saved: the rows there updated (amount, fee, currency, balance), the others added with their category */
  private List<BankTransactionDto> write(List<Planned> planned) {
    List<BankTransaction> toSave = new ArrayList<>();
    for (Planned p : planned) {
      BankTransaction tx = p.incoming();
      BankTransaction row = p.there();
      if (row == null) {
        toSave.add(tx);
      } else {
        row.setAmount(tx.getAmount());
        row.setFee(tx.getFee());
        row.setCurrency(tx.getCurrency());
        if (tx.getCumulativeAmount() != null) {
          row.setCumulativeAmount(tx.getCumulativeAmount());
        }
        toSave.add(row);
      }
    }
    categorizer.categorize(toSave.stream().filter(t -> t.getId() == null).toList());
    List<BankTransaction> saved = bankTransactionRepository.saveAllAndFlush(toSave);
    return bankTransactionMapper.toDto(saved);
  }

  private static List<Object> key(BankTransaction tx) {
    // the same instant whatever the Timestamp subclass or nanos the row was read with
    return List.of(tx.getDatetime().toInstant(), tx.getDescription());
  }

  static {
    // an .xlsx is a zip: no entry may inflate beyond 100 MB (zip bomb), the ratio check of POI stays on
    org.apache.poi.openxml4j.util.ZipSecureFile.setMaxEntrySize(100L * 1024 * 1024);
  }

  private List<BankTransactionDto> revolutCsv(MultipartFile file) throws IOException, CsvValidationException {
    String csvData = new String(file.getBytes());
    List<BankTransactionDto> bankTransactionDtos = new ArrayList<>();
    try (CSVReader reader = new CSVReader(new StringReader(csvData))) {
      String[] headers = reader.readNext();
      if (headers == null) return bankTransactionDtos;
      String[] data;
      while ((data = reader.readNext()) != null) {
        if (data.length != headers.length)
          throw new RuntimeException("Revolut CSV row has " + data.length + " columns but header has " + headers.length);
        Map<String, Object> rowData = new HashMap<>();
        for (int i = 0; i < headers.length; i++) rowData.put(headers[i], data[i]);
        bankTransactionDtos.add(bankTransactionMapper.toDtoFromRevolut(rowData));
      }
    }
    return bankTransactionDtos;
  }

  /** the account of every movement of Degiro's account statement */
  public static final String DEGIRO_ACCOUNT = "Degiro";

  /**
   * Degiro's account statement (Account.csv), read by column name in any of its languages, each row with its own
   * currency (dividends and withholdings in USD stay in USD). All in the account "Degiro", as before.
   */
  public List<BankTransactionDto> degiroCsv(MultipartFile file) throws IOException {
    List<BankTransactionDto> bankTransactionDtos = new ArrayList<>();
    for (DegiroCsv.CashMovement m : DegiroCsv.account(new String(file.getBytes(), StandardCharsets.UTF_8))) {
      BankTransactionDto dto = new BankTransactionDto();
      dto.setAccount(DEGIRO_ACCOUNT);
      dto.setDatetime(m.datetime());
      dto.setDescription(m.description());
      dto.setAmount(m.amount());
      dto.setFee(BigDecimal.ZERO);
      dto.setCurrency(m.currency());
      bankTransactionDtos.add(dto);
    }
    return bankTransactionDtos;
  }

  /** the first row of the movements in an Intesa Sanpaolo XLSX (the ones above are the bank's header) */
  public static final int SANPAOLO_FIRST_ROW = 19;

  public List<BankTransactionDto> xlsxSanpaolo(MultipartFile file) {
    List<BankTransactionDto> transactions = new ArrayList<>();
    try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
      Sheet sheet = workbook.getSheetAt(0);
      for (int i = SANPAOLO_FIRST_ROW; i <= sheet.getLastRowNum(); i++) {
        BankTransactionDto dto = sanpaoloRow(sheet.getRow(i));
        if (dto != null) {
          transactions.add(dto);
        }
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to read Sanpaolo XLSX", e);
    }
    return transactions;
  }

  /**
   * One row of an Intesa Sanpaolo XLSX: day (column 0), description (1), account or card (3, its spaces and slashes as
   * "_"), currency (6), amount (7); null when the row has no currency (not a movement). Throws when a cell is not of
   * its kind.
   */
  public static BankTransactionDto sanpaoloRow(Row row) {
    if (row == null || row.getCell(6) == null || row.getCell(6).getStringCellValue().isEmpty()) {
      return null;
    }
    java.sql.Date data = Utils.convertJavaToSqlDate(row.getCell(0).getDateCellValue());
    String conto = row.getCell(3).getStringCellValue();
    BigDecimal importo = BigDecimal.valueOf(row.getCell(7).getNumericCellValue());
    Currency valuta = Currency.getInstance(row.getCell(6).getStringCellValue());

    BankTransactionDto dto = new BankTransactionDto();
    dto.setAccount(conto.replace(" ", "_").replace("/", "_"));
    dto.setDatetime(new Timestamp(data.getTime()));
    dto.setDescription(row.getCell(1).getStringCellValue());
    dto.setAmount(importo);
    dto.setFee(BigDecimal.ZERO);
    dto.setCurrency(valuta.getCurrencyCode());
    return dto;
  }

  /** the header line of a Unicredit export: ";" between the columns, the ones the import reads among them */
  public static boolean unicreditHeader(String line) {
    List<String> headers = Arrays.stream(line.split(";")).map(String::strip).toList();
    return BankTransactionMapper.UNICREDIT_COLUMNS.stream().allMatch(headers::contains);
  }

  private List<BankTransactionDto> unicreditCsv(MultipartFile file) throws IOException {
    String csvData = new String(file.getBytes());
    List<BankTransactionDto> bankTransactionDtos = new ArrayList<>();
    String[] lines = csvData.split("\n");
    if (lines.length < 2) return bankTransactionDtos;
    String[] headers = lines[0].split(";");
    for (int i = 1; i < lines.length; i++) {
      String[] data = lines[i].split(";", -1);
      if (data.length != headers.length) throw new RuntimeException("Unicredit CSV row length mismatch");
      Map<String, Object> rowData = new HashMap<>();
      for (int j = 0; j < headers.length; j++) rowData.put(headers[j], data[j]);
      bankTransactionDtos.add(bankTransactionMapper.toDtoFromUnicredit(rowData));
    }
    return bankTransactionDtos;
  }

  /** the movements of a bank's file, as the import reads them; 400 FILE_UNREADABLE */
  private List<BankTransactionDto> read(MultipartFile file, BankName bankName) {
    try {
      return switch (bankName) {
        case Degiro -> degiroCsv(file);
        case Revolut -> revolutCsv(file);
        case Sanpaolo -> xlsxSanpaolo(file);
        case Unicredit -> unicreditCsv(file);
      };
    } catch (Exception e) {
      throw unreadable(bankName, e);
    }
  }

  private static ApiError unreadable(BankName bankName, Exception e) {
    // unreadable file or a format that does not match the bank: the user's fault, not a server error
    return new ApiError(HttpStatus.BAD_REQUEST, "FILE_UNREADABLE", "Cannot read the " + bankName + " file: " + e.getMessage(),
        Map.of("bank", bankName.name()), e);
  }

  private List<Planned> plan(List<BankTransactionDto> rows, BankName bankName) {
    try {
      return plan(rows, BankTransaction.Source.FILE);
    } catch (Exception e) {
      throw unreadable(bankName, e);
    }
  }

  /** the kind of file of each bank, for the history of the imports */
  private static String kind(BankName bankName) {
    return switch (bankName) {
      case Degiro -> ImportKind.DEGIRO_CASH.name();
      case Revolut -> ImportKind.REVOLUT.name();
      case Sanpaolo -> ImportKind.INTESA_XLSX.name();
      case Unicredit -> ImportKind.UNICREDIT.name();
    };
  }

  public List<BankTransactionDto> addTransactionsFromMultipartFile(MultipartFile file, BankName bankName) {
    List<Planned> planned = plan(read(file, bankName), bankName);
    List<BankTransactionDto> saved;
    try {
      saved = write(planned);
    } catch (Exception e) {
      throw unreadable(bankName, e);
    }
    int there = (int) planned.stream().filter(p -> p.there() != null).count();
    List<String> accounts = planned.stream().map(p -> p.incoming().getAccount()).distinct().toList();
    log.record(kind(bankName), List.of(file.getOriginalFilename() == null ? "" : file.getOriginalFilename()),
        accounts.size() == 1 ? accounts.getFirst() : null, planned.size() - there, there, null, true,
        "bank upload " + bankName + (accounts.size() > 1 ? ", accounts " + String.join(", ", accounts) : ""));
    return saved;
  }

  /**
   * What the upload of a bank's file would write, nothing written: the movements read ({@code rows}), how many are
   * already there ({@code existing}: same account, moment and description, the upload updates them) and how many
   * would be added ({@code fresh}), the accounts, the first and last day of the file.
   */
  public record UploadPreview(boolean dryRun, String bank, List<String> accounts, int rows, int existing, int fresh,
                              LocalDate firstDay, LocalDate lastDay) {
  }

  public UploadPreview previewFromMultipartFile(MultipartFile file, BankName bankName) {
    List<Planned> planned = plan(read(file, bankName), bankName);
    int there = (int) planned.stream().filter(p -> p.there() != null).count();
    List<String> accounts = planned.stream().map(p -> p.incoming().getAccount()).distinct().toList();
    LocalDate first = planned.stream().map(p -> p.incoming().getDatetime().toLocalDateTime().toLocalDate())
        .min(Comparator.naturalOrder()).orElse(null);
    LocalDate last = planned.stream().map(p -> p.incoming().getDatetime().toLocalDateTime().toLocalDate())
        .max(Comparator.naturalOrder()).orElse(null);
    return new UploadPreview(true, bankName.name(), accounts, planned.size(), there, planned.size() - there, first,
        last);
  }
}
