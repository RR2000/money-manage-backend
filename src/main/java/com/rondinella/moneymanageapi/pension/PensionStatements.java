package com.rondinella.moneymanageapi.pension;

import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * The yearly statements of a pension fund imported from their PDFs (a dry run by default). Merge only: a statement of
 * a year that is there is recognised and never changed; an operation that is there (same day, kind and amounts) is
 * never added twice; only what is missing is added. The fund is the one asked for, else the one named like the
 * statement, else the only fund; with no fund at all the real import creates one named after the statement.
 */
@Service
public class PensionStatements {

  public static final int MAX_FILES = 20;

  /**
   * NEW (added, or to be added), THERE (the same statement is there, or earlier in the batch), DIFFERENT (another
   * statement of that year is there: nothing of this file is written), OTHER_FUND (a statement of another fund than
   * the first file's), NOT_ADDING_UP (its operations do not make its totals: nothing written), UNREADABLE.
   */
  public enum Status { NEW, THERE, DIFFERENT, OTHER_FUND, NOT_ADDING_UP, UNREADABLE }

  public record FileView(String name, Integer year, LocalDate day, Status status, BigDecimal value,
                         BigDecimal tfrInYear, int movements, int movementsAdded, int movementsThere,
                         List<String> problems) {
  }

  /** {@code fundId} null with {@code newFund}: a fund named {@code fund} is (or would be) created */
  public record ImportResult(boolean dryRun, Long fundId, String fund, boolean newFund, List<FileView> files,
                             int statementsAdded, int movementsAdded, int movementsThere) {
  }

  private record Read(String name, PensionStatementPdf.Statement statement, Status status) {
  }

  private final PensionFundRepository funds;
  private final PensionFundStatementRepository statements;
  private final PensionFundHoldingRepository holdings;
  private final PensionFundMovementRepository movements;
  private final ImportLog log;

  public PensionStatements(PensionFundRepository funds, PensionFundStatementRepository statements,
                           PensionFundHoldingRepository holdings, PensionFundMovementRepository movements,
                           ImportLog log) {
    this.funds = funds;
    this.statements = statements;
    this.holdings = holdings;
    this.movements = movements;
    this.log = log;
  }

  @Transactional
  public ImportResult importFiles(List<MultipartFile> files, Long fundId, boolean dryRun) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES");
    }
    List<Read> reads = new ArrayList<>();
    for (MultipartFile f : files) {
      String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
      PensionStatementPdf.Statement s = null;
      Status status = null;
      try {
        IntesaPdf.Pages pages = IntesaPdf.read(f.getBytes());
        if (PensionStatementPdf.is(pages)) {
          s = PensionStatementPdf.read(pages);
          status = s.problems().isEmpty() ? null : Status.NOT_ADDING_UP;
        } else {
          status = Status.UNREADABLE;
        }
      } catch (Exception e) {
        status = Status.UNREADABLE;
      }
      reads.add(new Read(name, s, status));
    }
    PensionStatementPdf.Statement first = reads.stream().map(Read::statement).filter(Objects::nonNull).findFirst()
        .orElse(null);
    PensionFund fund = first == null ? null : fund(fundId, first);
    boolean newFund = first != null && fund == null;
    String fundName = fund != null ? fund.getName() : first == null ? null : newName(first);

    // what is there: the statements by year, the operations by key (how many of each)
    Map<String, Integer> there = new HashMap<>();
    if (fund != null) {
      for (PensionFundMovement m : movements.findByFundIdOrderByDayAscIdAsc(fund.getId())) {
        there.merge(key(m), 1, Integer::sum);
      }
    }
    Map<Integer, PensionStatementPdf.Statement> batch = new HashMap<>();
    List<FileView> views = new ArrayList<>();
    List<PensionStatementPdf.Statement> toSave = new ArrayList<>();
    List<PensionStatementPdf.Movement> toAdd = new ArrayList<>();
    List<Integer> toAddYear = new ArrayList<>();
    int added = 0;
    int matched = 0;
    int statementsAdded = 0;
    for (Read r : reads) {
      PensionStatementPdf.Statement s = r.statement();
      if (s == null) {
        views.add(new FileView(r.name(), null, null, r.status(), null, null, 0, 0, 0, List.of()));
        continue;
      }
      Status status = r.status();
      if (status == null && !sameFund(first, s)) {
        status = Status.OTHER_FUND;
      }
      if (status == null) {
        PensionStatementPdf.Statement earlier = batch.get(s.year());
        PensionFundStatement stored = earlier != null || fund == null ? null
            : statements.findByFundIdAndYear(fund.getId(), s.year()).orElse(null);
        if (earlier != null) {
          status = same(earlier, s) ? Status.THERE : Status.DIFFERENT;
        } else if (stored != null) {
          status = same(stored, s) ? Status.THERE : Status.DIFFERENT;
        } else {
          status = Status.NEW;
          batch.put(s.year(), s);
          toSave.add(s);
          statementsAdded++;
        }
      }
      int fileAdded = 0;
      int fileThere = 0;
      if (status == Status.NEW || status == Status.THERE) {
        // a multiset merge: of each operation, as many as the file has, less those already there
        Map<String, Integer> inFile = new LinkedHashMap<>();
        Map<String, List<PensionStatementPdf.Movement>> byKey = new HashMap<>();
        for (PensionStatementPdf.Movement m : s.movements()) {
          String k = key(m);
          inFile.merge(k, 1, Integer::sum);
          byKey.computeIfAbsent(k, x -> new ArrayList<>()).add(m);
        }
        for (Map.Entry<String, Integer> e : inFile.entrySet()) {
          int have = there.getOrDefault(e.getKey(), 0);
          int already = Math.min(have, e.getValue());
          fileThere += already;
          for (int i = already; i < e.getValue(); i++) {
            toAdd.add(byKey.get(e.getKey()).get(i));
            toAddYear.add(s.year());
            fileAdded++;
          }
          there.put(e.getKey(), Math.max(have, e.getValue()));
        }
      }
      added += fileAdded;
      matched += fileThere;
      views.add(new FileView(r.name(), s.year(), s.day(), status, s.value(),
          s.inYear() == null ? null : s.inYear().tfr(), s.movements().size(), fileAdded, fileThere, s.problems()));
    }

    if (!dryRun && first != null) {
      if (fund == null && (!toSave.isEmpty() || !toAdd.isEmpty())) {
        fund = create(first, fundName);
      }
      if (fund != null) {
        save(fund, toSave, toAdd, toAddYear);
      }
      int different = (int) views.stream().filter(v -> v.status() == Status.DIFFERENT).count();
      log.record(ImportKind.PENSION_FUND_STATEMENT.name(),
          files.stream().map(f -> f.getOriginalFilename() == null ? "" : f.getOriginalFilename()).toList(), fundName,
          added, matched, different,
          views.stream().allMatch(v -> v.status() == Status.NEW || v.status() == Status.THERE),
          "statements " + statementsAdded + ", operations " + added);
    }
    return new ImportResult(dryRun, fund == null ? null : fund.getId(), fundName, newFund, views, statementsAdded,
        added, matched);
  }

  /** the fund asked for; else the one named like the statement; else the only one; null: none (a new one) */
  private PensionFund fund(Long fundId, PensionStatementPdf.Statement s) {
    if (fundId != null) {
      return funds.findById(fundId).orElseThrow(NoSuchElementException::new);
    }
    List<PensionFund> all = funds.findAll();
    if (all.isEmpty()) {
      return null;
    }
    String printed = norm(s.fund());
    if (!printed.isEmpty()) {
      List<PensionFund> named = all.stream().filter(f -> norm(f.getName()).contains(printed)
          || norm(f.getProvider()).contains(printed) || printed.contains(norm(f.getName()))).toList();
      if (named.size() == 1) {
        return named.getFirst();
      }
    }
    if (all.size() == 1) {
      return all.getFirst();
    }
    throw new ApiError(HttpStatus.BAD_REQUEST, "PENSION_FUND_CHOICE", "PENSION_FUND_CHOICE");
  }

  private static boolean sameFund(PensionStatementPdf.Statement a, PensionStatementPdf.Statement b) {
    return norm(a.fund()).equals(norm(b.fund()));
  }

  private static String norm(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
  }

  /** "PREVIDENZA ESEMPIO" -> "Previdenza Esempio"; no name printed: "Pension fund" */
  private static String newName(PensionStatementPdf.Statement s) {
    if (s.fund() == null || s.fund().isBlank()) {
      return "Pension fund";
    }
    StringBuilder out = new StringBuilder();
    for (String w : s.fund().toLowerCase(Locale.ROOT).split("\\s+")) {
      if (!w.isEmpty()) {
        out.append(out.isEmpty() ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
      }
    }
    return out.toString();
  }

  private PensionFund create(PensionStatementPdf.Statement s, String name) {
    if (funds.count() >= PensionFunds.MAX_FUNDS) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "TOO_MANY", "TOO_MANY");
    }
    PensionFund f = new PensionFund();
    f.setName(name);
    f.setProvider(s.provider());
    f.setCurrency(PensionFunds.EURO);
    f.setCreatedAt(Instant.now());
    return funds.saveAndFlush(f);
  }

  private void save(PensionFund fund, List<PensionStatementPdf.Statement> toSave,
                    List<PensionStatementPdf.Movement> toAdd, List<Integer> years) {
    Instant now = Instant.now();
    for (PensionStatementPdf.Statement s : toSave) {
      PensionFundStatement st = new PensionFundStatement();
      st.setFundId(fund.getId());
      st.setYear(s.year());
      st.setStartDay(s.startDay());
      st.setStartValue(s.startValue());
      st.setDay(s.day());
      st.setValue(s.value());
      PensionStatementPdf.Totals t = s.sinceStart();
      st.setEmployeeTotal(t.employee());
      st.setEmployerTotal(t.employer());
      st.setTfrTotal(t.tfr());
      st.setOtherTotal(t.other());
      st.setWithdrawnTotal(t.withdrawn());
      st.setResultTotal(t.result());
      PensionStatementPdf.Totals y = s.inYear();
      st.setEmployeeYear(y.employee());
      st.setEmployerYear(y.employer());
      st.setTfrYear(y.tfr());
      st.setOtherYear(y.other());
      st.setWithdrawnYear(y.withdrawn());
      st.setResultYear(y.result());
      st.setImportedAt(now);
      statements.saveAndFlush(st);
      List<PensionFundHolding> hs = new ArrayList<>();
      for (PensionStatementPdf.Holding h : s.holdings()) {
        PensionFundHolding row = new PensionFundHolding();
        row.setStatementId(st.getId());
        row.setCompartment(h.compartment());
        row.setUnits(h.units());
        row.setNav(h.nav());
        row.setValue(h.value());
        hs.add(row);
      }
      holdings.saveAllAndFlush(hs);
    }
    List<PensionFundMovement> rows = new ArrayList<>();
    for (int i = 0; i < toAdd.size(); i++) {
      PensionStatementPdf.Movement m = toAdd.get(i);
      PensionFundMovement row = new PensionFundMovement();
      row.setFundId(fund.getId());
      row.setStatementYear(years.get(i));
      row.setDay(m.day());
      row.setKind(m.kind());
      row.setLabel(m.label());
      row.setCompartment(m.compartment());
      row.setEmployee(m.employee());
      row.setEmployer(m.employer());
      row.setTfr(m.tfr());
      row.setOther(m.other());
      row.setOutflow(m.outflow());
      row.setFees(m.fees());
      row.setInvested(m.invested());
      row.setNav(m.nav());
      row.setUnits(m.units());
      row.setImportedAt(now);
      rows.add(row);
    }
    movements.saveAllAndFlush(rows);
  }

  private static boolean same(PensionStatementPdf.Statement a, PensionStatementPdf.Statement b) {
    return a.day().equals(b.day()) && a.value().compareTo(b.value()) == 0
        && eq(a.sinceStart().tfr(), b.sinceStart().tfr()) && a.movements().size() == b.movements().size();
  }

  private static boolean same(PensionFundStatement a, PensionStatementPdf.Statement b) {
    return a.getDay().equals(b.day()) && a.getValue().compareTo(b.value()) == 0
        && eq(a.getTfrTotal(), b.sinceStart().tfr());
  }

  private static boolean eq(BigDecimal a, BigDecimal b) {
    return a == null ? b == null : b != null && a.compareTo(b) == 0;
  }

  /** an operation is the same when its day, kind and amounts are */
  static String key(PensionStatementPdf.Kind kind, LocalDate day, BigDecimal... amounts) {
    StringBuilder k = new StringBuilder(kind.name()).append('|').append(day);
    for (BigDecimal a : amounts) {
      k.append('|').append(a == null ? "-" : a.setScale(2, RoundingMode.HALF_UP).toPlainString());
    }
    return k.toString();
  }

  private static String key(PensionStatementPdf.Movement m) {
    return key(m.kind(), m.day(), m.employee(), m.employer(), m.tfr(), m.other(), m.outflow(), m.fees(), m.invested());
  }

  private static String key(PensionFundMovement m) {
    return key(m.getKind(), m.getDay(), m.getEmployee(), m.getEmployer(), m.getTfr(), m.getOther(), m.getOutflow(),
        m.getFees(), m.getInvested());
  }
}
