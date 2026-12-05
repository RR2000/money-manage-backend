package com.rondinella.moneymanageapi.salary;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The TFR the payslips say went to the pension fund against the TFR the fund's statements say it received, month by
 * month and year by year, with the differences explained where the statements explain them:
 * <ul>
 *   <li>timing: the TFR of a month reaches the fund later (usually the month after: December's in January), so part of
 *   a year's TFR is received in the next year ({@code toLaterYears}, {@code fromEarlierYears});</li>
 *   <li>not covered: payslip months whose TFR is due before the first statement imported, or can still arrive after
 *   the last one;</li>
 *   <li>no payslip: TFR the fund received for a month with no payslip imported;</li>
 *   <li>on top of the TFR the fund also received own (employee) and employer contributions, and took fees: shown, but
 *   they do not touch the TFR comparison.</li>
 * </ul>
 * Whatever is left is {@code unexplained}, never hidden: a payslip month with no TFR at the fund (MISSING), a received
 * amount that differs (AMOUNT_DIFFERENT), a fund row that matches no payslip (NOT_MATCHED).
 */
public final class TfrCheck {

  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final int MAX_LAG = 3;

  /**
   * RECEIVED: the same amount reached the fund {@code lag} months later; RECEIVED_TOGETHER: with the next month's in one
   * payment; AMOUNT_DIFFERENT: the fund received another amount (difference: fund less payslips); NOT_COVERED: due
   * outside the statements imported, or it can still arrive after the last one (up to {@code MAX_LAG} months late), so
   * the next statement says; MISSING: not at the fund although the statements cover every month it can arrive in.
   */
  public enum MonthStatus { RECEIVED, RECEIVED_TOGETHER, AMOUNT_DIFFERENT, NOT_COVERED, MISSING }

  /** NO_PAYSLIP: no payslip imported for the month it would be; NOT_MATCHED: a payslip is there, the amount is not */
  public enum RowStatus { NO_PAYSLIP, NOT_MATCHED }

  /** a TFR row of the fund: its day and amount; pending: received, not invested yet at the end of its year */
  public record FundRow(LocalDate day, BigDecimal tfr, boolean pending) {
  }

  /** the other money of a fund row, by its day: own and employer contributions, other, fees */
  public record FundOther(LocalDate day, BigDecimal employee, BigDecimal employer, BigDecimal other,
                          BigDecimal fees) {
  }

  /** a statement at the end of its year (all funds of that year together) */
  public record Statement(int year, LocalDate startDay, LocalDate day, BigDecimal value, BigDecimal tfrTotal,
                          BigDecimal employeeTotal, BigDecimal employerTotal, BigDecimal otherTotal) {
  }

  public record Month(String month, BigDecimal payslips, LocalDate fundDay, BigDecimal fund, MonthStatus status,
                      Integer lag, BigDecimal difference) {
  }

  public record Unmatched(LocalDate day, BigDecimal amount, boolean pending, RowStatus status) {
  }

  /**
   * One year: the payslips' TFR of its months, the TFR the fund received with a day in it; of the payslips' TFR what
   * arrived in a later year, of the fund's what was from earlier years' payslips; not covered; no payslip; what is
   * left. Then the fund's own and employer contributions, other, fees, what was pending at the end, and its value.
   */
  public record Year(int year, BigDecimal payslips, BigDecimal fund, BigDecimal toLaterYears,
                     BigDecimal fromEarlierYears, BigDecimal notCovered, BigDecimal noPayslip, BigDecimal unexplained,
                     BigDecimal employee, BigDecimal employer, BigDecimal other, BigDecimal fees, BigDecimal pending,
                     LocalDate valueDay, BigDecimal value) {
  }

  /**
   * The whole: from and to the days the statements cover, the usual months between a payslip and the fund, the totals
   * as in {@link Year}, what the latest statement says was paid in since the start (by source), its value.
   */
  public record View(LocalDate coveredFrom, LocalDate coveredTo, int usualLag, BigDecimal payslips, BigDecimal fund,
                     BigDecimal notCovered, BigDecimal noPayslip, BigDecimal unexplained, BigDecimal employee,
                     BigDecimal employer, BigDecimal other, BigDecimal fees, BigDecimal pending,
                     Statement latest, List<Year> years, List<Month> months, List<Unmatched> unmatched) {
  }

  private record Match(int row, int lag, MonthStatus status) {
  }

  private TfrCheck() {
  }

  /**
   * @param payslips the TFR to the fund of each payslip month (a month's payslips together), only the months with some
   * @param payslipMonths every month with a payslip imported, with TFR to the fund or not
   * @param rows the fund's TFR rows (a pending one only while no later statement has it again)
   * @param others the other money of the fund's rows
   * @param statements one per year, oldest first; none: nothing to check (null)
   */
  public static View of(NavigableMap<YearMonth, BigDecimal> payslips, Set<YearMonth> payslipMonths,
                        List<FundRow> rows, List<FundOther> others, List<Statement> statements) {
    if (statements.isEmpty()) {
      return null;
    }
    LocalDate coveredFrom = statements.getFirst().startDay() != null ? statements.getFirst().startDay().plusDays(1)
        : LocalDate.of(statements.getFirst().year(), 1, 1);
    LocalDate coveredTo = statements.getLast().day();
    List<FundRow> fund = rows.stream().filter(r -> r.tfr().signum() != 0)
        .sorted(Comparator.comparing(FundRow::day)).toList();
    List<YearMonth> months = new ArrayList<>(payslips.keySet());
    int lag = usualLag(payslips, fund);

    Map<YearMonth, Match> matched = new HashMap<>();
    boolean[] used = new boolean[fund.size()];
    // 1. the same amount, the usual months later; 2. the same amount, up to MAX_LAG months later
    for (int pass = 0; pass < 2; pass++) {
      for (YearMonth m : months) {
        if (matched.containsKey(m)) {
          continue;
        }
        for (int i = 0; i < fund.size(); i++) {
          int l = monthsBetween(m, fund.get(i).day());
          if (!used[i] && (pass == 0 ? l == lag : l >= 0 && l <= MAX_LAG) && same(fund.get(i).tfr(), payslips.get(m))) {
            used[i] = true;
            matched.put(m, new Match(i, l, MonthStatus.RECEIVED));
            break;
          }
        }
      }
    }
    // 3. two months paid together
    for (YearMonth m : months) {
      YearMonth next = m.plusMonths(1);
      if (matched.containsKey(m) || matched.containsKey(next) || !payslips.containsKey(next)) {
        continue;
      }
      BigDecimal both = payslips.get(m).add(payslips.get(next));
      for (int i = 0; i < fund.size(); i++) {
        int l = monthsBetween(next, fund.get(i).day());
        if (!used[i] && l >= 0 && l <= MAX_LAG && same(fund.get(i).tfr(), both)) {
          used[i] = true;
          matched.put(m, new Match(i, monthsBetween(m, fund.get(i).day()), MonthStatus.RECEIVED_TOGETHER));
          matched.put(next, new Match(i, l, MonthStatus.RECEIVED_TOGETHER));
          break;
        }
      }
    }
    // 4. another amount in the month it was due
    for (YearMonth m : months) {
      if (matched.containsKey(m)) {
        continue;
      }
      for (int i = 0; i < fund.size(); i++) {
        if (!used[i] && monthsBetween(m, fund.get(i).day()) == lag) {
          used[i] = true;
          matched.put(m, new Match(i, lag, MonthStatus.AMOUNT_DIFFERENT));
          break;
        }
      }
    }

    // the months
    List<Month> monthViews = new ArrayList<>();
    Map<Integer, BigDecimal[]> byYear = new TreeMap<>();
    TreeSet<Integer> years = new TreeSet<>();
    // [0] payslips [1] fund [2] toLater [3] fromEarlier [4] notCovered [5] noPayslip [6] employee [7] employer
    // [8] other [9] fees [10] pending
    for (YearMonth m : months) {
      BigDecimal p = payslips.get(m);
      add(byYear, m.getYear(), 0, p);
      Match x = matched.get(m);
      if (x != null) {
        FundRow r = fund.get(x.row());
        int receivedIn = r.day().getYear();
        if (receivedIn > m.getYear()) {
          add(byYear, m.getYear(), 2, p);
          add(byYear, receivedIn, 3, p);
        }
        BigDecimal difference = x.status() == MonthStatus.AMOUNT_DIFFERENT ? r.tfr().subtract(p) : null;
        monthViews.add(new Month(m.toString(), p, r.day(), r.tfr(), x.status(), x.lag(), difference));
      } else {
        // missing only when even the latest it can arrive (MAX_LAG months late) is in the statements
        LocalDate due = m.plusMonths(lag).atEndOfMonth();
        LocalDate latest = m.plusMonths(Math.max(lag, MAX_LAG)).atEndOfMonth();
        boolean covered = !due.isBefore(coveredFrom) && !latest.isAfter(coveredTo);
        if (!covered) {
          add(byYear, m.getYear(), 4, p);
        }
        monthViews.add(new Month(m.toString(), p, null, null, covered ? MonthStatus.MISSING : MonthStatus.NOT_COVERED,
            null, null));
      }
    }
    List<Unmatched> unmatched = new ArrayList<>();
    for (int i = 0; i < fund.size(); i++) {
      FundRow r = fund.get(i);
      add(byYear, r.day().getYear(), 1, r.tfr());
      if (r.pending()) {
        add(byYear, r.day().getYear(), 10, r.tfr());
      }
      if (used[i]) {
        continue;
      }
      // the payslip it would be: the usual months before (a pending row: the month of its day)
      YearMonth of = YearMonth.from(r.day()).minusMonths(r.pending() ? 0 : lag);
      boolean noPayslip = !payslipMonths.contains(of);
      if (noPayslip) {
        add(byYear, r.day().getYear(), 5, r.tfr());
      }
      unmatched.add(new Unmatched(r.day(), r.tfr(), r.pending(), noPayslip ? RowStatus.NO_PAYSLIP : RowStatus.NOT_MATCHED));
    }
    for (FundOther o : others) {
      int y = o.day().getYear();
      add(byYear, y, 6, o.employee());
      add(byYear, y, 7, o.employer());
      add(byYear, y, 8, o.other());
      add(byYear, y, 9, o.fees());
    }
    years.addAll(byYear.keySet());
    Map<Integer, Statement> statementOf = new HashMap<>();
    statements.forEach(s -> statementOf.put(s.year(), s));
    years.addAll(statementOf.keySet());

    List<Year> yearViews = new ArrayList<>();
    BigDecimal[] all = zeros();
    for (int y : years) {
      BigDecimal[] v = byYear.getOrDefault(y, zeros());
      for (int i = 0; i < v.length; i++) {
        all[i] = all[i].add(v[i]);
      }
      Statement s = statementOf.get(y);
      yearViews.add(new Year(y, v[0], v[1], v[2], v[3], v[4], v[5], unexplained(v), v[6], v[7], v[8], v[9], v[10],
          s == null ? null : s.day(), s == null ? null : s.value()));
    }
    // over all the years, the TFR moved between years cancels out
    BigDecimal total = clean(all[0].subtract(all[1]).subtract(all[4]).add(all[5]));
    return new View(coveredFrom, coveredTo, lag, all[0], all[1], all[4], all[5], total, all[6], all[7], all[8],
        all[9], all[10], statements.getLast(), yearViews, monthViews, unmatched);
  }

  /** payslips less fund, less what went to later years, plus what came from earlier, less not covered, plus no payslip */
  private static BigDecimal unexplained(BigDecimal[] v) {
    return clean(v[0].subtract(v[1]).subtract(v[2]).add(v[3]).subtract(v[4]).add(v[5]));
  }

  /** the months between a payslip and the fund that match the most amounts exactly (0 to 2; a tie: the fewer; none: 1) */
  private static int usualLag(NavigableMap<YearMonth, BigDecimal> payslips, List<FundRow> fund) {
    int best = 1;
    int bestCount = 0;
    for (int lag = 0; lag <= 2; lag++) {
      boolean[] used = new boolean[fund.size()];
      int count = 0;
      for (Map.Entry<YearMonth, BigDecimal> e : payslips.entrySet()) {
        for (int i = 0; i < fund.size(); i++) {
          if (!used[i] && monthsBetween(e.getKey(), fund.get(i).day()) == lag && same(fund.get(i).tfr(), e.getValue())) {
            used[i] = true;
            count++;
            break;
          }
        }
      }
      if (count > bestCount) {
        best = lag;
        bestCount = count;
      }
    }
    return best;
  }

  private static int monthsBetween(YearMonth m, LocalDate day) {
    return (int) ChronoUnit.MONTHS.between(m, YearMonth.from(day));
  }

  private static boolean same(BigDecimal a, BigDecimal b) {
    return a.subtract(b).abs().compareTo(CENT) <= 0;
  }

  private static BigDecimal clean(BigDecimal v) {
    return v.abs().compareTo(new BigDecimal("0.005")) < 0 ? BigDecimal.ZERO.setScale(2) : v;
  }

  private static BigDecimal[] zeros() {
    BigDecimal[] v = new BigDecimal[11];
    java.util.Arrays.fill(v, BigDecimal.ZERO.setScale(2));
    return v;
  }

  private static void add(Map<Integer, BigDecimal[]> byYear, int year, int what, BigDecimal amount) {
    if (amount != null) {
      BigDecimal[] v = byYear.computeIfAbsent(year, y -> zeros());
      v[what] = v[what].add(amount);
    }
  }
}
