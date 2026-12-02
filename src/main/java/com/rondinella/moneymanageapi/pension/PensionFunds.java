package com.rondinella.moneymanageapi.pension;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pension funds: what they are worth over time (estimates, then the fund's statements), in the net worth like the
 * other assets, and for FIRE a pot that opens only at its access age.
 */
@Service
public class PensionFunds {

  public static final int MAX_FUNDS = 10;
  public static final int MAX_ROWS = 2000;
  public static final int DEFAULT_ACCESS_AGE = 67;
  static final String EURO = "EUR";

  public record FundRequest(String name, String provider, String currency, Integer accessAge,
                            BigDecimal monthlyContribution) {
  }

  public record ValueRow(LocalDate day, BigDecimal contributed, BigDecimal value) {
  }

  /** the rows of one source, replacing every row of that source */
  public record ValuesRequest(PensionFundValue.Source source, List<ValueRow> rows) {
  }

  public record ValueView(LocalDate day, BigDecimal contributed, BigDecimal value, PensionFundValue.Source source) {
  }

  /**
   * A fund with its latest value (the latest day; a statement wins over an estimate of the same day), what was paid
   * in by then, the growth, whether that value is an estimate, and its rows as they count (oldest first).
   */
  public record View(long id, String name, String provider, String currency, Integer accessAge,
                     BigDecimal monthlyContribution, LocalDate valueDay, BigDecimal value, BigDecimal contributed,
                     BigDecimal growth, boolean estimate, List<ValueView> rows) {
  }

  /** for FIRE: the funds in euro, together: value today, what goes in a month, the access age given (null: none) */
  public record Locked(BigDecimal value, BigDecimal monthlyContribution, Integer accessAge, int funds) {
  }

  private final PensionFundRepository funds;
  private final PensionFundValueRepository values;

  public PensionFunds(PensionFundRepository funds, PensionFundValueRepository values) {
    this.funds = funds;
    this.values = values;
  }

  @Transactional(readOnly = true)
  public List<View> list() {
    return funds.findAll().stream().sorted(Comparator.comparing(PensionFund::getId)).map(this::view).toList();
  }

  @Transactional
  public View create(FundRequest request) {
    if (funds.count() >= MAX_FUNDS) {
      throw Checks.bad("TOO_MANY");
    }
    PensionFund f = new PensionFund();
    apply(f, request);
    f.setCreatedAt(Instant.now());
    funds.saveAndFlush(f);
    return view(f);
  }

  @Transactional
  public View update(long id, FundRequest request) {
    PensionFund f = funds.findById(id).orElseThrow(NoSuchElementException::new);
    apply(f, request);
    funds.saveAndFlush(f);
    return view(f);
  }

  @Transactional
  public void delete(long id) {
    PensionFund f = funds.findById(id).orElseThrow(NoSuchElementException::new);
    values.deleteByFundId(f.getId());
    funds.delete(f);
  }

  /** every row of {@code source} replaced by these (an empty list removes them, e.g. the estimates) */
  @Transactional
  public View replaceValues(long id, ValuesRequest request) {
    PensionFund f = funds.findById(id).orElseThrow(NoSuchElementException::new);
    if (request == null || request.source() == null || request.rows() == null) {
      throw Checks.bad("BAD_BODY");
    }
    if (request.rows().size() > MAX_ROWS) {
      throw Checks.bad("TOO_MANY");
    }
    LocalDate today = LocalDate.now(AccountPages.ZONE);
    Set<LocalDate> days = new HashSet<>();
    for (ValueRow r : request.rows()) {
      if (r == null || r.day() == null || r.day().isAfter(today) || !days.add(r.day())) {
        throw Checks.bad("PENSION_DAY");
      }
      if (r.value() == null || r.value().signum() < 0 || (r.contributed() != null && r.contributed().signum() < 0)) {
        throw Checks.bad("PENSION_VALUE");
      }
    }
    values.deleteByFundIdAndSource(f.getId(), request.source());
    values.flush();
    List<PensionFundValue> rows = new ArrayList<>();
    for (ValueRow r : request.rows()) {
      PensionFundValue v = new PensionFundValue();
      v.setFundId(f.getId());
      v.setDay(r.day());
      v.setContributed(r.contributed());
      v.setValue(r.value());
      v.setSource(request.source());
      rows.add(v);
    }
    values.saveAllAndFlush(rows);
    return view(f);
  }

  /** the value by day of one fund as it counts: one row a day, a statement winning over an estimate */
  NavigableMap<LocalDate, PensionFundValue> timeline(PensionFund f) {
    NavigableMap<LocalDate, PensionFundValue> byDay = new TreeMap<>();
    for (PensionFundValue v : values.findByFundIdOrderByDayAsc(f.getId())) {
      PensionFundValue there = byDay.get(v.getDay());
      if (there == null || v.getSource() == PensionFundValue.Source.STATEMENT) {
        byDay.put(v.getDay(), v);
      }
    }
    return byDay;
  }

  /** for the net worth: the funds in euro, each as its value by day (the last value before a day is its value) */
  @Transactional(readOnly = true)
  public List<NavigableMap<LocalDate, BigDecimal>> euroTimelines() {
    List<NavigableMap<LocalDate, BigDecimal>> out = new ArrayList<>();
    for (PensionFund f : funds.findAll()) {
      if (!EURO.equals(f.getCurrency())) {
        continue;
      }
      NavigableMap<LocalDate, BigDecimal> line = new TreeMap<>();
      timeline(f).forEach((day, v) -> line.put(day, v.getValue()));
      if (!line.isEmpty()) {
        out.add(line);
      }
    }
    return out;
  }

  /** for FIRE: the funds in euro together, on {@code today}; the lowest access age given (null: none given) */
  @Transactional(readOnly = true)
  public Locked locked(LocalDate today) {
    BigDecimal value = BigDecimal.ZERO;
    BigDecimal monthly = BigDecimal.ZERO;
    Integer age = null;
    int count = 0;
    for (PensionFund f : funds.findAll()) {
      if (!EURO.equals(f.getCurrency())) {
        continue;
      }
      count++;
      Map.Entry<LocalDate, PensionFundValue> last = timeline(f).floorEntry(today);
      if (last != null) {
        value = value.add(last.getValue().getValue());
      }
      if (f.getMonthlyContribution() != null) {
        monthly = monthly.add(f.getMonthlyContribution());
      }
      if (f.getAccessAge() != null && (age == null || f.getAccessAge() < age)) {
        age = f.getAccessAge();
      }
    }
    return new Locked(value, monthly, age, count);
  }

  private View view(PensionFund f) {
    NavigableMap<LocalDate, PensionFundValue> line = timeline(f);
    List<ValueView> rows = line.values().stream()
        .map(v -> new ValueView(v.getDay(), v.getContributed(), v.getValue(), v.getSource())).toList();
    Map.Entry<LocalDate, PensionFundValue> last = line.lastEntry();
    BigDecimal value = last == null ? null : last.getValue().getValue();
    BigDecimal contributed = last == null ? null : last.getValue().getContributed();
    return new View(f.getId(), f.getName(), f.getProvider(), f.getCurrency(), f.getAccessAge(),
        f.getMonthlyContribution(), last == null ? null : last.getKey(), value, contributed,
        value == null || contributed == null ? null : value.subtract(contributed),
        last != null && last.getValue().getSource() == PensionFundValue.Source.ESTIMATE, rows);
  }

  private static void apply(PensionFund f, FundRequest r) {
    if (r == null) {
      throw Checks.bad("BAD_BODY");
    }
    String name = r.name() == null ? "" : r.name().strip();
    if (name.isEmpty() || name.length() > 100) {
      throw Checks.bad("PENSION_NAME");
    }
    String provider = r.provider() == null || r.provider().isBlank() ? null : r.provider().strip();
    if (provider != null && provider.length() > 100) {
      throw Checks.bad("PENSION_NAME");
    }
    String currency = r.currency() == null || r.currency().isBlank() ? EURO : r.currency().strip().toUpperCase(Locale.ROOT);
    if (!currency.matches("[A-Z]{3}")) {
      throw Checks.bad("PENSION_CURRENCY");
    }
    if (r.accessAge() != null && (r.accessAge() < 50 || r.accessAge() > 80)) {
      throw Checks.bad("PENSION_ACCESS_AGE");
    }
    if (r.monthlyContribution() != null && r.monthlyContribution().signum() < 0) {
      throw Checks.bad("PENSION_CONTRIBUTION");
    }
    f.setName(name);
    f.setProvider(provider);
    f.setCurrency(currency);
    f.setAccessAge(r.accessAge());
    f.setMonthlyContribution(r.monthlyContribution());
  }
}
