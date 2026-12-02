package com.rondinella.moneymanageapi.fx;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

/**
 * The euro reference rates of the European Central Bank by day (units of a currency for one euro), shared by every user
 * (public schema): the whole history read once by the server, then every working day. A day without a rate (week-end,
 * holiday) takes the last one before it. Only the server reads them.
 */
@Slf4j
@Service
public class FxRates {

  public static final String EURO = "EUR";
  public static final String HISTORY_URL = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist.zip";

  private final JdbcTemplate jdbc;
  private final String url;
  private final boolean enabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
      .followRedirects(HttpClient.Redirect.NORMAL).build();

  public FxRates(JdbcTemplate jdbc, @Value("${app.fx.url:" + HISTORY_URL + "}") String url,
                 @Value("${app.fx.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.url = url;
    this.enabled = enabled;
  }

  /** the rates read now: by currency, units for one euro by day */
  public static final class Table {
    private final Map<String, NavigableMap<LocalDate, BigDecimal>> rates;

    public Table(Map<String, NavigableMap<LocalDate, BigDecimal>> rates) {
      this.rates = rates;
    }

    /** units of {@code currency} for one euro on {@code day} (the last known by then; null when none) */
    public BigDecimal perEuro(String currency, LocalDate day) {
      if (currency == null || EURO.equalsIgnoreCase(currency)) {
        return BigDecimal.ONE;
      }
      NavigableMap<LocalDate, BigDecimal> r = rates.get(currency.toUpperCase(Locale.ROOT));
      Map.Entry<LocalDate, BigDecimal> e = r == null ? null : r.floorEntry(day);
      if (e == null && r != null) {
        e = r.ceilingEntry(day);
      }
      return e == null ? null : e.getValue();
    }

    /** {@code amount} in euro on {@code day}; null when the currency has no rate */
    public BigDecimal toEuro(BigDecimal amount, String currency, LocalDate day) {
      if (amount == null) {
        return null;
      }
      BigDecimal rate = perEuro(currency, day);
      return rate == null || rate.signum() == 0 ? null : amount.divide(rate, 2, RoundingMode.HALF_UP);
    }

    public boolean knows(String currency) {
      return currency == null || EURO.equalsIgnoreCase(currency) || rates.containsKey(currency.toUpperCase(Locale.ROOT));
    }
  }

  public Table table() {
    Map<String, NavigableMap<LocalDate, BigDecimal>> out = new HashMap<>();
    jdbc.query("SELECT currency, day, per_eur FROM public.fx_rate", rs -> {
      out.computeIfAbsent(rs.getString(1), k -> new TreeMap<>()).put(rs.getDate(2).toLocalDate(), rs.getBigDecimal(3));
    });
    return new Table(out);
  }

  /** at start, in the background: the history when there is none yet */
  @EventListener(ApplicationReadyEvent.class)
  public void atStart() {
    if (!enabled) {
      return;
    }
    Thread.ofVirtual().name("fx-rates").start(() -> {
      try {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM public.fx_rate", Integer.class);
        if (n == null || n == 0) {
          log.info("Exchange rates: {} stored", refresh());
        }
      } catch (RuntimeException e) {
        log.warn("Exchange rates: {}", e.getClass().getSimpleName());
      }
    });
  }

  /** every working day after the ECB publishes (about 16:00 CET) */
  @Scheduled(cron = "${app.fx.cron:0 30 17 * * MON-FRI}", zone = "Europe/Rome")
  public void daily() {
    if (enabled) {
      try {
        refresh();
      } catch (RuntimeException e) {
        log.warn("Exchange rates: {}", e.getClass().getSimpleName());
      }
    }
  }

  /** the whole history file of the ECB: the days not stored yet are added; how many */
  public int refresh() {
    byte[] zip;
    try {
      HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
          .header("User-Agent", "money-manage").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
      if (r.statusCode() != 200) {
        log.warn("Exchange rates: HTTP {}", r.statusCode());
        return 0;
      }
      zip = r.body();
    } catch (IOException e) {
      log.warn("Exchange rates: unreachable");
      return 0;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 0;
    }
    Map<String, NavigableMap<LocalDate, BigDecimal>> rates = parse(unzip(zip));
    // the whole history is about 270,000 rows: in batches, the days already there left as they are
    java.util.List<Object[]> batch = new java.util.ArrayList<>();
    int stored = 0;
    for (Map.Entry<String, NavigableMap<LocalDate, BigDecimal>> c : rates.entrySet()) {
      for (Map.Entry<LocalDate, BigDecimal> d : c.getValue().entrySet()) {
        batch.add(new Object[] {c.getKey(), Date.valueOf(d.getKey()), d.getValue()});
        if (batch.size() == 1000) {
          stored += insert(batch);
          batch.clear();
        }
      }
    }
    stored += insert(batch);
    return stored;
  }

  private int insert(java.util.List<Object[]> rows) {
    if (rows.isEmpty()) {
      return 0;
    }
    int n = 0;
    for (int r : jdbc.batchUpdate("INSERT INTO public.fx_rate (currency, day, per_eur) VALUES (?, ?, ?) "
        + "ON CONFLICT (currency, day) DO NOTHING", rows)) {
      n += Math.max(r, 0);
    }
    return n;
  }

  static String unzip(byte[] zip) {
    try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
      if (in.getNextEntry() == null) {
        return "";
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalArgumentException("not a zip", e);
    }
  }

  /** "Date,USD,JPY,...," then "2026-12-01,1.0432,160.12,...,N/A,": units for one euro by currency and day */
  static Map<String, NavigableMap<LocalDate, BigDecimal>> parse(String csv) {
    Map<String, NavigableMap<LocalDate, BigDecimal>> out = new HashMap<>();
    String[] lines = csv.split("\r?\n");
    if (lines.length == 0) {
      return out;
    }
    String[] head = lines[0].split(",");
    for (int i = 1; i < lines.length; i++) {
      String[] cells = lines[i].split(",");
      if (cells.length < 2 || cells[0].isBlank()) {
        continue;
      }
      LocalDate day = LocalDate.parse(cells[0].strip());
      for (int c = 1; c < cells.length && c < head.length; c++) {
        String v = cells[c].strip();
        String currency = head[c].strip();
        if (currency.isEmpty() || v.isEmpty() || v.equals("N/A")) {
          continue;
        }
        out.computeIfAbsent(currency, k -> new TreeMap<>()).put(day, new BigDecimal(v));
      }
    }
    return out;
  }
}
