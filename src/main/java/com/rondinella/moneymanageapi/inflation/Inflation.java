package com.rondinella.moneymanageapi.inflation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Real Italian inflation from an official open series, shared by every user (public schema).
 * <p>
 * The series is Eurostat's HICP for Italy, all items, monthly index 2015=100 (dataset {@code prc_hicp_minr}, ECOICOP
 * ver. 2; it replaces {@code prc_hicp_midx}, discontinued at the end of 2025). Why this one: it is the official consumer
 * price index of Italy harmonised across the EU (the one the ECB targets), it goes back to January 1996, and Eurostat
 * serves it through a stable open API without credentials. ISTAT's NIC is almost the same index (it differs mainly on
 * temporary price cuts), but its SDMX service is slow and often unavailable.
 * <p>
 * Read every Monday at 05:20 (Europe/Rome) and at start when the data are missing or older than a week, in the
 * background: the app never waits for it. If the source cannot be reached the data already stored stay as they are
 * (the error is kept, and shown with the date of the data).
 */
@Service
public class Inflation {

  private static final Logger log = LoggerFactory.getLogger(Inflation.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  public static final String SERIES = "HICP_IT_TOTAL_I15";
  public static final String SOURCE = "Eurostat HICP (prc_hicp_minr), Italy, all items, 2015=100";
  public static final String DEFAULT_URL = "https://ec.europa.eu/eurostat/api/dissemination/statistics/1.0/data/"
      + "prc_hicp_minr?format=JSON&lang=EN&geo=IT&coicop18=TOTAL&unit=I15&freq=M";
  /** without data: the plan's old default, 2% a year */
  public static final BigDecimal FALLBACK_RATE = new BigDecimal("2.0");
  static final int MIN_MONTHS = 120;

  /**
   * What the app shows and uses: {@code defaultRate} (the 10-year average rounded to 0.1, or 2 without data) is the
   * plan's default inflation; rates in percent a year; {@code lastMonth} the newest month with a value.
   */
  public record Info(String source, String series, YearMonth firstMonth, YearMonth lastMonth, BigDecimal last12Months,
                     BigDecimal tenYearAverage, BigDecimal twentyYearAverage, BigDecimal defaultRate,
                     Instant sourceUpdated, Instant fetchedAt, String lastError, boolean available) {
  }

  public record Point(YearMonth month, BigDecimal index) {
  }

  private final JdbcTemplate jdbc;
  private final String url;
  private final boolean enabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private volatile NavigableMap<YearMonth, Double> cache;

  public Inflation(JdbcTemplate jdbc, @Value("${app.inflation.url:" + DEFAULT_URL + "}") String url,
                   @Value("${app.inflation.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.url = url;
    this.enabled = enabled;
  }

  // --- reading the source ---------------------------------------------------------------------------------------

  /** at start: read the source in the background when the data are missing or older than a week */
  @EventListener(ApplicationReadyEvent.class)
  public void atStart() {
    if (!enabled) {
      return;
    }
    Instant fetched = jdbc.query("SELECT fetched_at FROM public.price_index_series WHERE series = ?",
        rs -> rs.next() && rs.getTimestamp(1) != null ? rs.getTimestamp(1).toInstant() : null, SERIES);
    if (fetched == null || fetched.isBefore(Instant.now().minus(Duration.ofDays(7)))) {
      Thread.ofVirtual().name("inflation-refresh").start(this::refreshQuietly);
    }
  }

  @Scheduled(cron = "${app.inflation.cron:0 20 5 * * MON}", zone = "Europe/Rome")
  public void weekly() {
    if (enabled) {
      refreshQuietly();
    }
  }

  private void refreshQuietly() {
    try {
      refresh();
    } catch (RuntimeException e) {
      log.warn("Inflation refresh failed ({})", e.getClass().getSimpleName());
    }
  }

  /** reads the series from the source and stores it; returns how many months it has, -1 if the source failed */
  public int refresh() {
    String error;
    try {
      HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
          .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        error = "HTTP_" + response.statusCode();
      } else {
        Parsed parsed = parse(response.body());
        if (parsed.values().size() < MIN_MONTHS) {
          error = "BAD_DATA";
        } else {
          store(parsed);
          log.info("Inflation: {} months up to {}", parsed.values().size(), parsed.values().lastKey());
          return parsed.values().size();
        }
      }
    } catch (IOException e) {
      error = "UNREACHABLE";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      error = "UNREACHABLE";
    } catch (RuntimeException e) {
      error = "BAD_DATA";
    }
    log.warn("Inflation: the source did not answer ({}), the stored data stay", error);
    upsertSeries(null, false, error);
    return -1;
  }

  record Parsed(NavigableMap<YearMonth, Double> values, Instant updated) {
  }

  /** Eurostat's JSON-stat 2.0: the time dimension's index -> position in {@code value} */
  static Parsed parse(String body) {
    JsonNode root = JSON.readTree(body);
    JsonNode times = root.path("dimension").path("time").path("category").path("index");
    JsonNode values = root.path("value");
    if (!times.isObject() || !values.isObject()) {
      throw new IllegalArgumentException("not JSON-stat");
    }
    NavigableMap<YearMonth, Double> out = new TreeMap<>();
    for (String month : times.propertyNames()) {
      JsonNode v = values.path(String.valueOf(times.path(month).asInt()));
      if (v.isNumber() && v.asDouble() > 0) {
        out.put(YearMonth.parse(month), v.asDouble());
      }
    }
    Instant updated = null;
    try {
      String u = root.path("updated").asString("");
      // Eurostat writes the offset without a colon: 2026-12-01T11:00:00+0100
      updated = u.isEmpty() ? null : OffsetDateTime.parse(u,
          java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[XXX][XX]")).toInstant();
    } catch (RuntimeException e) {
      // no date: fine
    }
    return new Parsed(out, updated);
  }

  private void store(Parsed parsed) {
    List<Object[]> rows = new ArrayList<>();
    parsed.values().forEach((m, v) -> rows.add(new Object[]{SERIES, Date.valueOf(m.atDay(1)),
        BigDecimal.valueOf(v).setScale(4, RoundingMode.HALF_UP)}));
    jdbc.batchUpdate("INSERT INTO public.price_index (series, month, value) VALUES (?, ?, ?) "
        + "ON CONFLICT (series, month) DO UPDATE SET value = EXCLUDED.value", rows);
    upsertSeries(parsed.updated(), true, null);
    cache = null;
  }

  private void upsertSeries(Instant sourceUpdated, boolean fetched, String error) {
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.update("INSERT INTO public.price_index_series (series, source, source_updated, fetched_at, last_attempt, "
            + "last_error) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (series) DO UPDATE SET source = EXCLUDED.source, "
            + "source_updated = COALESCE(EXCLUDED.source_updated, price_index_series.source_updated), "
            + "fetched_at = COALESCE(EXCLUDED.fetched_at, price_index_series.fetched_at), "
            + "last_attempt = EXCLUDED.last_attempt, last_error = EXCLUDED.last_error",
        SERIES, SOURCE, sourceUpdated == null ? null : Timestamp.from(sourceUpdated), fetched ? now : null, now, error);
  }

  // --- using it ---------------------------------------------------------------------------------------------

  /** the monthly index, oldest first (cached until the next refresh) */
  public NavigableMap<YearMonth, Double> index() {
    NavigableMap<YearMonth, Double> c = cache;
    if (c == null) {
      NavigableMap<YearMonth, Double> m = new TreeMap<>();
      jdbc.query("SELECT month, value FROM public.price_index WHERE series = ? ORDER BY month", rs -> {
        m.put(YearMonth.from(rs.getDate(1).toLocalDate()), rs.getBigDecimal(2).doubleValue());
      }, SERIES);
      c = Collections.unmodifiableNavigableMap(m);
      cache = c;
    }
    return c;
  }

  /** for the tests: the index is read again from the database */
  public void forget() {
    cache = null;
  }

  public Info info() {
    NavigableMap<YearMonth, Double> idx = index();
    Map<String, Object> meta = jdbc.query("SELECT source_updated, fetched_at, last_error FROM public.price_index_series "
        + "WHERE series = ?", rs -> {
      if (!rs.next()) {
        return Map.of();
      }
      Map<String, Object> m = new java.util.HashMap<>();
      if (rs.getTimestamp(1) != null) {
        m.put("updated", rs.getTimestamp(1).toInstant());
      }
      if (rs.getTimestamp(2) != null) {
        m.put("fetched", rs.getTimestamp(2).toInstant());
      }
      if (rs.getString(3) != null) {
        m.put("error", rs.getString(3));
      }
      return m;
    }, SERIES);
    if (idx.isEmpty()) {
      return new Info(SOURCE, SERIES, null, null, null, null, null, FALLBACK_RATE, (Instant) meta.get("updated"),
          (Instant) meta.get("fetched"), (String) meta.get("error"), false);
    }
    YearMonth last = idx.lastKey();
    BigDecimal ten = yearly(idx, last.minusYears(10), last);
    return new Info(SOURCE, SERIES, idx.firstKey(), last, yearly(idx, last.minusMonths(12), last), ten,
        yearly(idx, last.minusYears(20), last), defaultRate(ten), (Instant) meta.get("updated"),
        (Instant) meta.get("fetched"), (String) meta.get("error"), true);
  }

  /** the plan's default inflation: the 10-year average rounded to 0.1, 2 without data */
  public BigDecimal defaultRate() {
    return info().defaultRate();
  }

  static BigDecimal defaultRate(BigDecimal tenYears) {
    return tenYears == null ? FALLBACK_RATE : tenYears.setScale(1, RoundingMode.HALF_UP);
  }

  /** the average yearly rate (compound) from {@code from} to {@code to}, in percent with 2 decimals; null without data */
  static BigDecimal yearly(NavigableMap<YearMonth, Double> idx, YearMonth from, YearMonth to) {
    Double a = idx.get(from);
    Double b = idx.get(to);
    long months = java.time.temporal.ChronoUnit.MONTHS.between(from, to);
    if (a == null || b == null || months <= 0) {
      return null;
    }
    double rate = Math.pow(b / a, 12.0 / months) - 1;
    return BigDecimal.valueOf(rate * 100).setScale(2, RoundingMode.HALF_UP);
  }

  /** the average yearly rate (compound, a fraction) from {@code from} to the newest month; null without data */
  public Double yearlySince(YearMonth from) {
    NavigableMap<YearMonth, Double> idx = index();
    if (idx.isEmpty()) {
      return null;
    }
    YearMonth start = idx.ceilingKey(from);
    YearMonth last = idx.lastKey();
    if (start == null || !start.isBefore(last)) {
      return null;
    }
    long months = java.time.temporal.ChronoUnit.MONTHS.between(start, last);
    return Math.pow(idx.get(last) / idx.get(start), 12.0 / months) - 1;
  }

  /**
   * How many euro of {@code to} one euro of {@code from} is worth in purchasing power: index(to) / index(from), with
   * months outside the data at the nearest month with a value. 1 without data.
   */
  public double factor(YearMonth from, YearMonth to) {
    NavigableMap<YearMonth, Double> idx = index();
    if (idx.isEmpty()) {
      return 1;
    }
    return value(idx, to) / value(idx, from);
  }

  private static double value(NavigableMap<YearMonth, Double> idx, YearMonth month) {
    Map.Entry<YearMonth, Double> e = idx.floorEntry(month);
    return (e != null ? e : idx.firstEntry()).getValue();
  }

  /** the index from {@code from} on (for the charts of the web app) */
  public List<Point> points(YearMonth from) {
    List<Point> out = new ArrayList<>();
    index().tailMap(from, true).forEach((m, v) -> out.add(new Point(m, BigDecimal.valueOf(v))));
    return out;
  }
}
