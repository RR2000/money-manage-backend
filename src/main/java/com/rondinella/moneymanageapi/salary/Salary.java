package com.rondinella.moneymanageapi.salary;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.banktransactions.BankTransactionRepository;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdf;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.imports.ImportKind;
import com.rondinella.moneymanageapi.imports.ImportLog;
import com.rondinella.moneymanageapi.pension.PensionFund;
import com.rondinella.moneymanageapi.pension.PensionFundRepository;
import com.rondinella.moneymanageapi.pension.PensionFundValue;
import com.rondinella.moneymanageapi.pension.PensionFundMovement;
import com.rondinella.moneymanageapi.pension.PensionFundMovementRepository;
import com.rondinella.moneymanageapi.pension.PensionFundStatement;
import com.rondinella.moneymanageapi.pension.PensionFundStatementRepository;
import com.rondinella.moneymanageapi.pension.PensionFundValueRepository;
import com.rondinella.moneymanageapi.pension.PensionFunds;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * The salary: payslips and yearly tax certificates imported from their PDFs (a dry run first; then only what is not
 * there yet is added, nothing is changed), each month's net pay matched to the bank credit of its pay day, the years
 * added up and checked against the certificate, and the TFR paid to a pension fund, which can rebuild the fund's
 * estimated values from what was really paid in.
 */
@Service
public class Salary {

  public static final int MAX_FILES = 60;
  /** how far from the pay day the bank credit of the net pay may be */
  static final int DAYS_BEFORE = 3;
  static final int DAYS_AFTER = 5;

  public enum Kind { PAYSLIP, CERTIFICATE }

  /**
   * What happens to a file: NEW (added, or to be added), THERE (the same is already there or earlier in the batch),
   * DIFFERENT (another one for that month or year is there: nothing changes; delete it first), NOT_ADDING_UP (its lines
   * do not make its totals), UNREADABLE (not a payslip nor a certificate of a known layout).
   */
  public enum Status { NEW, THERE, DIFFERENT, NOT_ADDING_UP, UNREADABLE }

  public record FileView(String name, Kind kind, String period, Status status, BigDecimal gross, BigDecimal net,
                         List<String> problems) {
  }

  public record ImportResult(boolean dryRun, List<FileView> files, int payslipsAdded, int certificatesAdded) {
  }

  /** the bank credit of a pay day: the movement, its amount, and how far it is from the net pay (bank less net) */
  public record BankMatch(long transactionId, String account, LocalDate day, BigDecimal amount, BigDecimal difference) {
  }

  public record MonthView(long id, String employer, int year, int month, boolean thirteenth, LocalDate payDay,
                          BigDecimal gross, BigDecimal deductions, BigDecimal net, BigDecimal taxable,
                          BigDecimal incomeTax, BigDecimal social, BigDecimal regionalTax, BigDecimal municipalTax,
                          BigDecimal tfrToFund, BigDecimal tfrToTreasury, BigDecimal overtime, BigDecimal bonus,
                          BigDecimal thirteenthPay, BigDecimal benefits, BankMatch bank,
                          /** the net pay of the payslips paid on the same day, together (a December and its 13th) */
                          BigDecimal netOfPayDay,
                          /** the monthly pay of the contract that month: no overtime, one-offs, holidays or arrears */
                          BigDecimal basePay) {
  }

  /** a figure of the certificate against the same figure added up from the payslips of its year */
  public record Check(String name, BigDecimal payslips, BigDecimal certificate, BigDecimal difference) {
  }

  public record YearView(int year, int payslips, BigDecimal gross, BigDecimal net, BigDecimal taxable,
                         BigDecimal incomeTax, BigDecimal social, BigDecimal regionalTax, BigDecimal municipalTax,
                         BigDecimal tfrToFund, BigDecimal tfrToTreasury, BigDecimal overtime, BigDecimal bonus,
                         BigDecimal thirteenthPay, Long certificateId, List<Check> checks) {
  }

  /**
   * The months, the years, the TFR to the fund of all the payslips, and that TFR against the fund's statements (null:
   * no statement imported; see {@link TfrCheck}).
   */
  public record Overview(List<MonthView> months, List<YearView> years, BigDecimal tfrToFund, TfrCheck.View tfrCheck) {
  }

  public record LineView(String section, String code, String description, String category, BigDecimal quantity,
                         BigDecimal base, BigDecimal rate, BigDecimal figurative, BigDecimal deduction,
                         BigDecimal earning) {
  }

  /** one row of the rebuilt estimate of a pension fund */
  public record EstimateRow(LocalDate day, BigDecimal paidIn, boolean fromPayslips, BigDecimal contributed,
                            BigDecimal value) {
  }

  /**
   * The estimate of a pension fund rebuilt from the payslips: what each month paid in (the payslips' TFR, the fund's
   * monthly contribution for a month without a payslip), grown at the one monthly rate that makes the fund's latest
   * statement (none: no growth). What the payslips paid in up to the statement against what the statement says.
   */
  public record Estimate(boolean dryRun, long fundId, LocalDate statementDay, BigDecimal statementValue,
                         BigDecimal statementContributed, BigDecimal contributed, BigDecimal fromPayslips,
                         BigDecimal difference, BigDecimal monthlyRate, BigDecimal yearlyRate, List<EstimateRow> rows) {
  }

  private final PayslipRepository payslips;
  private final PayslipLineRepository lines;
  private final TaxCertificateRepository certificates;
  private final BankTransactionRepository transactions;
  private final PensionFundRepository funds;
  private final PensionFundValueRepository fundValues;
  private final PensionFunds pension;
  private final PensionFundStatementRepository fundStatements;
  private final PensionFundMovementRepository fundMovements;
  private final ImportLog log;

  public Salary(PayslipRepository payslips, PayslipLineRepository lines, TaxCertificateRepository certificates,
                BankTransactionRepository transactions, PensionFundRepository funds,
                PensionFundValueRepository fundValues, PensionFunds pension,
                PensionFundStatementRepository fundStatements, PensionFundMovementRepository fundMovements,
                ImportLog log) {
    this.payslips = payslips;
    this.lines = lines;
    this.certificates = certificates;
    this.transactions = transactions;
    this.funds = funds;
    this.fundValues = fundValues;
    this.pension = pension;
    this.fundStatements = fundStatements;
    this.fundMovements = fundMovements;
    this.log = log;
  }

  // ---------------------------------------------------------------- import

  @Transactional
  public ImportResult importFiles(List<MultipartFile> files, boolean dryRun) {
    if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "FILES", "FILES");
    }
    List<FileView> views = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    int added = 0;
    int addedCertificates = 0;
    for (MultipartFile f : files) {
      String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
      IntesaPdf.Pages pages;
      try {
        pages = IntesaPdf.read(f.getBytes());
      } catch (Exception e) {
        views.add(new FileView(name, null, null, Status.UNREADABLE, null, null, List.of()));
        continue;
      }
      if (PayslipPdf.is(pages)) {
        PayslipPdf.Slip s;
        try {
          s = PayslipPdf.read(pages);
        } catch (RuntimeException e) {
          views.add(new FileView(name, Kind.PAYSLIP, null, Status.UNREADABLE, null, null, List.of()));
          continue;
        }
        String period = period(s.year(), s.month(), s.thirteenth());
        Status status;
        if (!s.problems().isEmpty() || s.employer() == null) {
          status = Status.NOT_ADDING_UP;
        } else if (!seen.add("P " + s.employer() + " " + period)) {
          status = Status.THERE;
        } else {
          Payslip there = payslips.findByEmployerAndYearAndMonthAndThirteenth(s.employer(), s.year(), s.month(),
              s.thirteenth()).orElse(null);
          status = there == null ? Status.NEW : same(there, s) ? Status.THERE : Status.DIFFERENT;
        }
        if (status == Status.NEW) {
          added++;
          if (!dryRun) {
            save(s);
          }
        }
        views.add(new FileView(name, Kind.PAYSLIP, period, status, s.gross(), s.net(), s.problems()));
      } else if (TaxCertificatePdf.is(pages)) {
        TaxCertificatePdf.Certificate c;
        try {
          c = TaxCertificatePdf.read(pages);
        } catch (RuntimeException e) {
          views.add(new FileView(name, Kind.CERTIFICATE, null, Status.UNREADABLE, null, null, List.of()));
          continue;
        }
        Status status;
        if (!seen.add("C " + c.year())) {
          status = Status.THERE;
        } else {
          TaxCertificate there = certificates.findByYear(c.year()).orElse(null);
          status = there == null ? Status.NEW : same(there, c) ? Status.THERE : Status.DIFFERENT;
        }
        if (status == Status.NEW) {
          addedCertificates++;
          if (!dryRun) {
            save(c);
          }
        }
        views.add(new FileView(name, Kind.CERTIFICATE, String.valueOf(c.year()), status, c.income(), null,
            List.of()));
      } else {
        views.add(new FileView(name, null, null, Status.UNREADABLE, null, null, List.of()));
      }
    }
    if (!dryRun) {
      boolean certificatesOnly = views.stream().allMatch(v -> v.kind() == Kind.CERTIFICATE);
      int there = (int) views.stream().filter(v -> v.status() == Status.THERE).count();
      log.record((certificatesOnly ? ImportKind.TAX_CERTIFICATE : ImportKind.PAYSLIP).name(),
          files.stream().map(f -> f.getOriginalFilename() == null ? "" : f.getOriginalFilename()).toList(), null,
          added + addedCertificates, there, null,
          views.stream().allMatch(v -> v.status() == Status.NEW || v.status() == Status.THERE),
          "payslips " + added + ", certificates " + addedCertificates);
    }
    return new ImportResult(dryRun, views, added, addedCertificates);
  }

  static String period(int year, int month, boolean thirteenth) {
    return String.format(Locale.ROOT, "%04d-%02d%s", year, month, thirteenth ? "-13" : "");
  }

  private static boolean same(Payslip p, PayslipPdf.Slip s) {
    return p.getGross().compareTo(s.gross()) == 0 && p.getNet().compareTo(s.net()) == 0
        && p.getDeductions().compareTo(s.deductions()) == 0;
  }

  private static boolean same(TaxCertificate t, TaxCertificatePdf.Certificate c) {
    return eq(t.getIncome(), c.income()) && eq(t.getIncomeTax(), c.incomeTax())
        && eq(t.getSocialEmployee(), c.socialEmployee());
  }

  private static boolean eq(BigDecimal a, BigDecimal b) {
    return a == null ? b == null : b != null && a.compareTo(b) == 0;
  }

  private void save(PayslipPdf.Slip s) {
    Payslip p = new Payslip();
    p.setEmployer(s.employer());
    p.setYear(s.year());
    p.setMonth(s.month());
    p.setThirteenth(s.thirteenth());
    p.setPayDay(s.payDay());
    p.setGross(s.gross());
    p.setDeductions(s.deductions());
    p.setNet(s.net());
    p.setTaxable(s.taxable());
    p.setIncomeTax(s.incomeTax());
    p.setSocial(s.social());
    p.setRegionalTax(s.localTax("regionale"));
    p.setMunicipalTax(s.localTax("comunale"));
    p.setTfrToFund(s.tfrToFund());
    p.setTfrToTreasury(s.tfrToTreasury());
    p.setImportedAt(Instant.now());
    payslips.saveAndFlush(p);
    List<PayslipLine> rows = new ArrayList<>();
    int position = 0;
    for (PayslipPdf.Line l : s.lines()) {
      PayslipLine r = new PayslipLine();
      r.setPayslipId(p.getId());
      r.setPosition(position++);
      r.setSection(l.section());
      r.setCode(l.code() == null ? null : cut(l.code(), 20));
      r.setDescription(cut(l.description(), 120));
      r.setCategory(l.category());
      r.setQuantity(l.quantity());
      r.setBase(l.base());
      r.setRate(l.rate());
      r.setFigurative(l.figurative());
      r.setDeduction(l.deduction());
      r.setEarning(l.earning());
      rows.add(r);
    }
    lines.saveAllAndFlush(rows);
  }

  private void save(TaxCertificatePdf.Certificate c) {
    TaxCertificate t = new TaxCertificate();
    t.setYear(c.year());
    t.setIncome(c.income());
    t.setIncomeTax(c.incomeTax());
    t.setRegionalTax(c.regionalTax());
    t.setMunicipalAdvance(c.municipalAdvance());
    t.setMunicipalBalance(c.municipalBalance());
    t.setMunicipalNextAdvance(c.municipalNextAdvance());
    t.setSocialTaxable(c.socialTaxable());
    t.setSocialEmployee(c.socialEmployee());
    t.setImportedAt(Instant.now());
    certificates.saveAndFlush(t);
  }

  private static String cut(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max);
  }

  @Transactional
  public void deletePayslip(long id) {
    Payslip p = payslips.findById(id).orElseThrow(NoSuchElementException::new);
    lines.deleteByPayslipId(p.getId());
    payslips.delete(p);
  }

  @Transactional
  public void deleteCertificate(long id) {
    certificates.delete(certificates.findById(id).orElseThrow(NoSuchElementException::new));
  }

  // ---------------------------------------------------------------- reading

  @Transactional(readOnly = true)
  public List<LineView> lines(long id) {
    Payslip p = payslips.findById(id).orElseThrow(NoSuchElementException::new);
    return lines.findByPayslipIdInOrderByPayslipIdAscPositionAsc(List.of(p.getId())).stream()
        .map(l -> new LineView(l.getSection().name(), l.getCode(), l.getDescription(), l.getCategory().name(),
            l.getQuantity(), l.getBase(), l.getRate(), l.getFigurative(), l.getDeduction(), l.getEarning()))
        .toList();
  }

  @Transactional(readOnly = true)
  public Overview overview() {
    List<Payslip> all = payslips.findAllByOrderByYearAscMonthAscThirteenthAsc();
    Map<Long, List<PayslipLine>> byPayslip = new LinkedHashMap<>();
    if (!all.isEmpty()) {
      for (PayslipLine l : lines.findByPayslipIdInOrderByPayslipIdAscPositionAsc(
          all.stream().map(Payslip::getId).toList())) {
        byPayslip.computeIfAbsent(l.getPayslipId(), k -> new ArrayList<>()).add(l);
      }
    }
    Map<LocalDate, BigDecimal> netByDay = new TreeMap<>();
    for (Payslip p : all) {
      if (p.getPayDay() != null) {
        netByDay.merge(p.getPayDay(), p.getNet(), BigDecimal::add);
      }
    }
    Map<LocalDate, BankMatch> matches = matches(netByDay, all);
    List<MonthView> months = new ArrayList<>();
    for (Payslip p : all) {
      List<PayslipLine> ls = byPayslip.getOrDefault(p.getId(), List.of());
      months.add(new MonthView(p.getId(), p.getEmployer(), p.getYear(), p.getMonth(), p.isThirteenth(), p.getPayDay(),
          p.getGross(), p.getDeductions(), p.getNet(), p.getTaxable(), p.getIncomeTax(), p.getSocial(),
          p.getRegionalTax(), p.getMunicipalTax(), p.getTfrToFund(), p.getTfrToTreasury(),
          earnings(ls, PayslipPdf.Category.OVERTIME), earnings(ls, PayslipPdf.Category.BONUS),
          earnings(ls, PayslipPdf.Category.THIRTEENTH), figurative(ls, PayslipPdf.Category.BENEFIT),
          p.getPayDay() == null ? null : matches.get(p.getPayDay()),
          p.getPayDay() == null ? null : netByDay.get(p.getPayDay()), basePay(ls)));
    }
    Map<Integer, TaxCertificate> byYear = new TreeMap<>();
    certificates.findAllByOrderByYearAsc().forEach(c -> byYear.put(c.getYear(), c));
    Set<Integer> years = new java.util.TreeSet<>(byYear.keySet());
    all.forEach(p -> years.add(p.getYear()));
    List<YearView> yearViews = new ArrayList<>();
    for (int year : years) {
      List<MonthView> ms = months.stream().filter(m -> m.year() == year).toList();
      TaxCertificate c = byYear.get(year);
      yearViews.add(new YearView(year, ms.size(), sum(ms, MonthView::gross), sum(ms, MonthView::net),
          sum(ms, MonthView::taxable), sum(ms, MonthView::incomeTax), sum(ms, MonthView::social),
          sum(ms, MonthView::regionalTax), sum(ms, MonthView::municipalTax), sum(ms, MonthView::tfrToFund),
          sum(ms, MonthView::tfrToTreasury), sum(ms, MonthView::overtime), sum(ms, MonthView::bonus),
          sum(ms, MonthView::thirteenthPay), c == null ? null : c.getId(),
          c == null ? List.of() : checks(c, ms, all, byPayslip)));
    }
    return new Overview(months, yearViews, sum(months, MonthView::tfrToFund), tfrCheck(all));
  }

  /**
   * The payslips' TFR to the fund against the statements of the funds imported (all funds together). A PENDING row (paid
   * in, not invested at the end of its year) counts only while no later statement of its fund is there: the next
   * statement has it again as a contribution.
   */
  private TfrCheck.View tfrCheck(List<Payslip> all) {
    List<PensionFundStatement> stored = fundStatements.findAllByOrderByYearAscFundIdAsc();
    if (stored.isEmpty()) {
      return null;
    }
    Map<Long, Integer> lastYear = new java.util.HashMap<>();
    Map<Integer, TfrCheck.Statement> byYear = new TreeMap<>();
    for (PensionFundStatement s : stored) {
      lastYear.merge(s.getFundId(), s.getYear(), Math::max);
      TfrCheck.Statement there = byYear.get(s.getYear());
      byYear.put(s.getYear(), there == null
          ? new TfrCheck.Statement(s.getYear(), s.getStartDay(), s.getDay(), s.getValue(), s.getTfrTotal(),
              s.getEmployeeTotal(), s.getEmployerTotal(), s.getOtherTotal())
          : new TfrCheck.Statement(s.getYear(), min(there.startDay(), s.getStartDay()), max(there.day(), s.getDay()),
              plus(there.value(), s.getValue()), plus(there.tfrTotal(), s.getTfrTotal()),
              plus(there.employeeTotal(), s.getEmployeeTotal()), plus(there.employerTotal(), s.getEmployerTotal()),
              plus(there.otherTotal(), s.getOtherTotal())));
    }
    List<TfrCheck.FundRow> rows = new ArrayList<>();
    List<TfrCheck.FundOther> others = new ArrayList<>();
    for (PensionFundMovement m : fundMovements.findAllByOrderByDayAscIdAsc()) {
      boolean pending = m.getKind() == com.rondinella.moneymanageapi.pension.PensionStatementPdf.Kind.PENDING;
      if (pending && lastYear.getOrDefault(m.getFundId(), m.getStatementYear()) > m.getStatementYear()) {
        continue;
      }
      if (m.getTfr().signum() != 0) {
        rows.add(new TfrCheck.FundRow(m.getDay(), m.getTfr(), pending));
      }
      others.add(new TfrCheck.FundOther(m.getDay(), m.getEmployee(), m.getEmployer(), m.getOther(), m.getFees()));
    }
    java.util.NavigableMap<YearMonth, BigDecimal> tfr = new TreeMap<>();
    Set<YearMonth> months = new HashSet<>();
    for (Payslip p : all) {
      YearMonth m = YearMonth.of(p.getYear(), p.getMonth());
      months.add(m);
      if (p.getTfrToFund() != null && p.getTfrToFund().signum() > 0) {
        tfr.merge(m, p.getTfrToFund(), BigDecimal::add);
      }
    }
    return TfrCheck.of(tfr, months, rows, others, new ArrayList<>(byYear.values()));
  }

  private static LocalDate min(LocalDate a, LocalDate b) {
    return a == null ? b : b == null || a.isBefore(b) ? a : b;
  }

  private static LocalDate max(LocalDate a, LocalDate b) {
    return a == null ? b : b == null || a.isAfter(b) ? a : b;
  }

  private static BigDecimal plus(BigDecimal a, BigDecimal b) {
    return a == null ? b : b == null ? a : a.add(b);
  }

  /**
   * The certificate against the payslips of its year: the income, the income tax and the social contributions added
   * up; the regional tax and the municipal balance of the year as the December payslip says they are due.
   */
  private static List<Check> checks(TaxCertificate c, List<MonthView> ms, List<Payslip> all,
                                    Map<Long, List<PayslipLine>> byPayslip) {
    List<Check> out = new ArrayList<>();
    out.add(check("income", sum(ms, MonthView::taxable), c.getIncome()));
    out.add(check("incomeTax", sum(ms, MonthView::incomeTax), c.getIncomeTax()));
    out.add(check("social", sum(ms, MonthView::social), c.getSocialEmployee()));
    Payslip december = all.stream().filter(p -> p.getYear() == c.getYear() && p.getMonth() == 12 && !p.isThirteenth())
        .findFirst().orElse(null);
    if (december != null) {
      List<PayslipLine> ls = byPayslip.getOrDefault(december.getId(), List.of());
      out.add(check("regionalTax", due(ls, "regionale", c.getYear()), c.getRegionalTax()));
      out.add(check("municipalBalance", due(ls, "comunale", c.getYear()), c.getMunicipalBalance()));
    }
    return out;
  }

  private static Check check(String name, BigDecimal payslips, BigDecimal certificate) {
    return new Check(name, payslips, certificate,
        payslips == null || certificate == null ? null : payslips.subtract(certificate));
  }

  private static BigDecimal due(List<PayslipLine> ls, String kind, int year) {
    return ls.stream().filter(l -> l.getSection() == PayslipPdf.Section.LOCAL_TAX && l.getFigurative() != null
            && l.getQuantity() != null && l.getQuantity().intValue() == year
            && l.getDescription().toLowerCase(Locale.ROOT).contains(kind))
        .map(PayslipLine::getFigurative).reduce(BigDecimal::add).orElse(null);
  }

  private static BigDecimal earnings(List<PayslipLine> ls, PayslipPdf.Category category) {
    return ls.stream().filter(l -> l.getSection() == PayslipPdf.Section.PAY && l.getCategory() == category)
        .map(PayslipLine::getEarning).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /** words of a line of base pay that is not the monthly pay itself: holidays or leave paid out, arrears */
  private static final List<String> NOT_MONTHLY = List.of("festivit", "ferie", "r.o.l", "rol ", "permess", "arretrat");

  /**
   * The monthly pay of the contract: the lines of base pay ("Retribuzione", "Paga base"...) less the ones that pay
   * out holidays or leave not taken, or arrears of an earlier month. A raise shows here and only here.
   */
  static BigDecimal basePay(List<PayslipLine> ls) {
    return ls.stream().filter(l -> l.getSection() == PayslipPdf.Section.PAY
            && l.getCategory() == PayslipPdf.Category.BASE && l.getEarning() != null
            && NOT_MONTHLY.stream().noneMatch(w -> (l.getDescription() + " ").toLowerCase(Locale.ROOT).contains(w)))
        .map(PayslipLine::getEarning).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static BigDecimal figurative(List<PayslipLine> ls, PayslipPdf.Category category) {
    return ls.stream().filter(l -> l.getSection() == PayslipPdf.Section.PAY && l.getCategory() == category)
        .map(PayslipLine::getFigurative).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static <T> BigDecimal sum(List<T> rows, java.util.function.Function<T, BigDecimal> what) {
    return rows.stream().map(what).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /**
   * For each pay day the credit of a bank account that is its net pay: a credit of exactly that amount from a few days
   * before to a few days after, the nearest day first; else the credit whose text names the employer, the nearest in
   * amount. Movements written by the app itself (a derived savings account) are not credits.
   */
  private Map<LocalDate, BankMatch> matches(Map<LocalDate, BigDecimal> netByDay, List<Payslip> all) {
    Map<LocalDate, BankMatch> out = new TreeMap<>();
    if (netByDay.isEmpty()) {
      return out;
    }
    LocalDate first = ((TreeMap<LocalDate, BigDecimal>) netByDay).firstKey().minusDays(DAYS_BEFORE);
    LocalDate last = ((TreeMap<LocalDate, BigDecimal>) netByDay).lastKey().plusDays(DAYS_AFTER + 1);
    List<BankTransaction> credits = transactions.findByDatetimeBetweenAndAmountGreaterThanOrderByDatetimeAscIdAsc(
        Timestamp.from(first.atStartOfDay(AccountPages.ZONE).toInstant()),
        Timestamp.from(last.atStartOfDay(AccountPages.ZONE).toInstant()), BigDecimal.ZERO);
    Set<String> employers = new HashSet<>();
    for (Payslip p : all) {
      String word = p.getEmployer() == null ? "" : p.getEmployer().strip().split("\\s+")[0];
      if (word.length() >= 4) {
        employers.add(word.toLowerCase(Locale.ROOT));
      }
    }
    Set<Long> used = new HashSet<>();
    for (Map.Entry<LocalDate, BigDecimal> e : netByDay.entrySet()) {
      LocalDate day = e.getKey();
      BigDecimal net = e.getValue();
      BankTransaction best = null;
      long bestScore = Long.MAX_VALUE;
      for (BankTransaction t : credits) {
        if (used.contains(t.getId()) || t.getSource() == BankTransaction.Source.DERIVED) {
          continue;
        }
        LocalDate d = t.getDatetime().toInstant().atZone(AccountPages.ZONE).toLocalDate();
        long days = ChronoUnit.DAYS.between(day, d);
        if (days < -DAYS_BEFORE || days > DAYS_AFTER) {
          continue;
        }
        boolean exact = t.getAmount().compareTo(net) == 0;
        String text = t.getDescription() == null ? "" : t.getDescription().toLowerCase(Locale.ROOT);
        boolean named = employers.stream().anyMatch(text::contains);
        if (!exact && !named) {
          continue;
        }
        // exact amounts first, by distance in days; then the named ones by distance in amount
        long score = exact ? Math.abs(days)
            : 1_000_000L + t.getAmount().subtract(net).abs().movePointRight(2).longValue() * 10 + Math.abs(days);
        if (score < bestScore) {
          bestScore = score;
          best = t;
        }
      }
      if (best != null) {
        used.add(best.getId());
        out.put(day, new BankMatch(best.getId(), best.getAccount(),
            best.getDatetime().toInstant().atZone(AccountPages.ZONE).toLocalDate(), best.getAmount(),
            best.getAmount().subtract(net)));
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- pension fund

  /**
   * The estimate of a pension fund rebuilt from the payslips (see {@link Estimate}); with {@code dryRun=false} its
   * ESTIMATE rows are replaced by these. Nothing else of the fund changes; a statement keeps winning on its day.
   */
  @Transactional
  public Estimate pensionEstimate(long fundId, boolean dryRun) {
    PensionFund fund = funds.findById(fundId).orElseThrow(NoSuchElementException::new);
    Map<YearMonth, BigDecimal> paid = new TreeMap<>();
    YearMonth lastPayslip = null;
    for (Payslip p : payslips.findAllByOrderByYearAscMonthAscThirteenthAsc()) {
      YearMonth m = YearMonth.of(p.getYear(), p.getMonth());
      lastPayslip = lastPayslip == null || m.isAfter(lastPayslip) ? m : lastPayslip;
      if (p.getTfrToFund() != null && p.getTfrToFund().signum() > 0) {
        paid.merge(m, p.getTfrToFund(), BigDecimal::add);
      }
    }
    if (paid.isEmpty()) {
      throw new ApiError(HttpStatus.BAD_REQUEST, "NO_TFR_TO_FUND", "NO_TFR_TO_FUND");
    }
    PensionFundValue statement = fundValues.findByFundIdOrderByDayAsc(fund.getId()).stream()
        .filter(v -> v.getSource() == PensionFundValue.Source.STATEMENT)
        .max(Comparator.comparing(PensionFundValue::getDay)).orElse(null);
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    LocalDate end = statement != null ? statement.getDay() : today;
    YearMonth first = ((TreeMap<YearMonth, BigDecimal>) paid).firstKey();
    // the months: from the first TFR paid in to the last month end before the statement (or today)
    List<YearMonth> months = new ArrayList<>();
    for (YearMonth m = first; m.atEndOfMonth().isBefore(end); m = m.plusMonths(1)) {
      months.add(m);
    }
    BigDecimal monthly = fund.getMonthlyContribution() == null ? BigDecimal.ZERO : fund.getMonthlyContribution();
    List<BigDecimal> in = new ArrayList<>();
    List<Boolean> fromPayslips = new ArrayList<>();
    for (YearMonth m : months) {
      boolean covered = lastPayslip != null && !m.isAfter(lastPayslip);
      in.add(covered ? paid.getOrDefault(m, BigDecimal.ZERO) : monthly);
      fromPayslips.add(covered);
    }
    double rate = 0;
    if (statement != null && !months.isEmpty()) {
      double tail = ChronoUnit.DAYS.between(months.getLast().atEndOfMonth(), statement.getDay()) / 30.4375;
      double target = statement.getValue().doubleValue();
      double low = -0.05;
      double high = 0.05;
      for (int i = 0; i < 200; i++) {
        double mid = (low + high) / 2;
        if (grow(in, mid) * Math.pow(1 + mid, tail) < target) {
          low = mid;
        } else {
          high = mid;
        }
      }
      rate = (low + high) / 2;
    }
    List<EstimateRow> rows = new ArrayList<>();
    double value = 0;
    BigDecimal contributed = BigDecimal.ZERO;
    BigDecimal byPayslips = BigDecimal.ZERO;
    for (int i = 0; i < months.size(); i++) {
      value = value * (1 + rate) + in.get(i).doubleValue();
      contributed = contributed.add(in.get(i));
      if (fromPayslips.get(i)) {
        byPayslips = byPayslips.add(in.get(i));
      }
      rows.add(new EstimateRow(months.get(i).atEndOfMonth(), in.get(i), fromPayslips.get(i), contributed,
          BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)));
    }
    if (!dryRun) {
      pension.replaceValues(fund.getId(), new PensionFunds.ValuesRequest(PensionFundValue.Source.ESTIMATE,
          rows.stream().filter(r -> !r.day().isAfter(today))
              .map(r -> new PensionFunds.ValueRow(r.day(), r.contributed(), r.value())).toList()));
    }
    BigDecimal yearly = BigDecimal.valueOf(Math.pow(1 + rate, 12) - 1).round(new MathContext(6));
    return new Estimate(dryRun, fund.getId(), statement == null ? null : statement.getDay(),
        statement == null ? null : statement.getValue(), statement == null ? null : statement.getContributed(),
        contributed, byPayslips,
        statement == null || statement.getContributed() == null ? null
            : contributed.subtract(statement.getContributed()),
        BigDecimal.valueOf(rate).round(new MathContext(6)), yearly, rows);
  }

  /** the value at the end of the last month of paying in {@code in}, one a month, growing at {@code rate} a month */
  private static double grow(List<BigDecimal> in, double rate) {
    double v = 0;
    for (BigDecimal c : in) {
      v = v * (1 + rate) + c.doubleValue();
    }
    return v;
  }
}
