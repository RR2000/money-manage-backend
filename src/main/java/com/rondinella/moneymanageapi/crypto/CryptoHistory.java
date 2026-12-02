package com.rondinella.moneymanageapi.crypto;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Daily euro prices of the past, for the history of the crypto bought years ago (the daily price source only has the
 * last year): read once by the server, never by a user's computer, and kept in {@code public.crypto_price} next to the
 * daily ones (a day already there is not changed).
 * <ul>
 *   <li>Source: the public market data of Binance (daily candles, close price): the pair with EUR when there is one,
 *   else with USDT (or BTC, ETH, BNB) converted with the euro price of that coin on the same day. USD stablecoins with
 *   USDT; USDT itself from the EUR/USDT pair.</li>
 *   <li>When Binance does not answer (blocked, down), the EUR pairs of Coinbase. Coins neither knows (delisted) keep the
 *   prices of their own trades (CryptoPortfolio).</li>
 *   <li>One asset at a time, written as soon as it is read: the assets still to read are in
 *   {@code public.crypto_history_todo}, so a restart goes on from there (at start and once a day). Only the euro prices
 *   of the quote coins are kept in memory during a run.</li>
 *   <li>A few calls a second at most; a busy or failing source is tried again a few times, then the asset waits for the
 *   next run (at most {@value #MAX_ATTEMPTS} runs). A source that refuses the server (Binance 418) stops the run.</li>
 * </ul>
 */
@Slf4j
@Service
public class CryptoHistory {

  public static final String BINANCE_URL = "https://data-api.binance.vision";
  public static final String COINBASE_URL = "https://api.exchange.coinbase.com";
  static final List<String> QUOTES = List.of("USDT", "BTC", "ETH", "BNB");
  static final Set<String> USD_STABLE = Set.of("USDT", "USDC", "BUSD", "FDUSD", "TUSD", "USDP", "DAI");
  static final int MAX_ATTEMPTS = 5;
  /** calls of one request before giving up on it (busy or failing source) */
  static final int TRIES = 3;
  private static final int BATCH = 500;
  private static final long DAY_MS = 86_400_000L;
  private static final long MAX_WAIT_S = 120;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** an answer: status (-1: no answer), body, seconds to wait from Retry-After (0: none) */
  record Reply(int status, String body, long retryAfter) {
  }

  /** the euro prices of a quote coin over a range, reused while the range covers what is asked */
  record Known(LocalDate from, LocalDate to, NavigableMap<LocalDate, BigDecimal> prices) {
  }

  /** the source is busy or failing now: the asset is read again in a later run */
  static class Unavailable extends RuntimeException {
    Unavailable(String message) {
      super(message, null, false, false);
    }
  }

  /** the source refuses this server (Binance 418, banned for a while): the run stops */
  static class Refused extends Unavailable {
    Refused(String message) {
      super(message);
    }
  }

  private final JdbcTemplate jdbc;
  private final String binance;
  private final String coinbase;
  private final boolean enabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private final AtomicBoolean running = new AtomicBoolean();
  /** a GET (tests give their recorded answers) */
  Function<String, Reply> get = this::fetch;
  /** the pauses between calls and before a retry (not in the tests) */
  boolean pauses = true;

  public CryptoHistory(JdbcTemplate jdbc, @Value("${app.crypto.history.binance-url:" + BINANCE_URL + "}") String binance,
                       @Value("${app.crypto.history.coinbase-url:" + COINBASE_URL + "}") String coinbase,
                       @Value("${app.crypto.prices.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.binance = binance;
    this.coinbase = coinbase;
    this.enabled = enabled;
  }

  /** the past prices of these assets from their first day on, in the background (only where prices are read at all) */
  public void backfillInBackground(Map<String, LocalDate> firstDays) {
    if (!enabled || firstDays.isEmpty()) {
      return;
    }
    firstDays.forEach((a, day) -> {
      String asset = a.toUpperCase(Locale.ROOT);
      if (!asset.equals(CryptoPortfolio.EURO)) {
        jdbc.update("INSERT INTO public.crypto_history_todo (symbol, from_day) VALUES (?, ?) ON CONFLICT (symbol) DO UPDATE "
            + "SET from_day = LEAST(crypto_history_todo.from_day, EXCLUDED.from_day), attempts = 0", asset, Date.valueOf(day));
      }
    });
    start();
  }

  /** what a restart left to read */
  @EventListener(ApplicationReadyEvent.class)
  public void resume() {
    if (enabled) {
      start();
    }
  }

  /** the assets that waited for a busy source */
  @Scheduled(cron = "${app.crypto.history.cron:0 10 6 * * *}", zone = "Europe/Rome")
  public void retry() {
    if (enabled) {
      start();
    }
  }

  private void start() {
    if (!running.compareAndSet(false, true)) {
      return;
    }
    Thread.ofVirtual().name("crypto-history").start(() -> {
      try {
        int n = run(LocalDate.now(ZoneOffset.UTC));
        if (n > 0) {
          log.info("Crypto history: {} daily prices stored", n);
        }
      } catch (RuntimeException e) {
        log.warn("Crypto history: stopped, {}: {}", e.getClass().getSimpleName(), e.getMessage());
      } finally {
        running.set(false);
      }
    });
  }

  /** the assets still to read, one at a time (also those added meanwhile); how many days were stored */
  int run(LocalDate today) {
    int stored = 0;
    Map<String, Known> quotes = new HashMap<>();
    Set<String> tried = new HashSet<>();
    while (true) {
      Map<String, Object> todo = jdbc.queryForList("SELECT symbol, from_day FROM public.crypto_history_todo "
          + "WHERE attempts < ? ORDER BY symbol", MAX_ATTEMPTS).stream()
          .filter(r -> !tried.contains((String) r.get("symbol"))).findFirst().orElse(null);
      if (todo == null) {
        return stored;
      }
      String asset = (String) todo.get("symbol");
      LocalDate from = ((Date) todo.get("from_day")).toLocalDate();
      tried.add(asset);
      try {
        stored += backfill(asset, from, today, quotes);
        // a first day moved back meanwhile stays to read
        jdbc.update("DELETE FROM public.crypto_history_todo WHERE symbol = ? AND from_day >= ?", asset, Date.valueOf(from));
      } catch (Unavailable e) {
        jdbc.update("UPDATE public.crypto_history_todo SET attempts = attempts + 1, last_error = ? WHERE symbol = ?",
            shorten(e.getMessage(), 120), asset);
        if (e instanceof Refused) {
          throw e;
        }
        log.info("Crypto history: {} later, {}", asset, e.getMessage());
      }
    }
  }

  /** the past prices of one asset from {@code from} up to the first day already there (or today); days stored */
  int backfill(String asset, LocalDate from, LocalDate today, Map<String, Known> quotes) {
    LocalDate to = today;
    LocalDate earliest = jdbc.queryForObject("SELECT MIN(day) FROM public.crypto_price WHERE symbol = ?", LocalDate.class, asset);
    if (earliest != null) {
      if (!earliest.isAfter(from)) {
        return 0;
      }
      to = earliest.minusDays(1);
    }
    if (to.isBefore(from)) {
      return 0;
    }
    Map<LocalDate, BigDecimal> days = euroPrices(asset, from, to, quotes);
    int stored = 0;
    List<Object[]> batch = new ArrayList<>(BATCH);
    for (Map.Entry<LocalDate, BigDecimal> d : days.entrySet()) {
      batch.add(new Object[]{asset, Date.valueOf(d.getKey()), d.getValue()});
      if (batch.size() == BATCH) {
        stored += insert(batch);
        batch.clear();
      }
    }
    stored += insert(batch);
    jdbc.update("INSERT INTO public.crypto_asset (symbol, source_id) VALUES (?, NULL) ON CONFLICT (symbol) DO NOTHING", asset);
    if (days.isEmpty()) {
      log.info("Crypto history: no past prices for {}", asset);
    }
    return stored;
  }

  private int insert(List<Object[]> rows) {
    if (rows.isEmpty()) {
      return 0;
    }
    int n = 0;
    for (int r : jdbc.batchUpdate("INSERT INTO public.crypto_price (symbol, day, eur) VALUES (?, ?, ?) "
        + "ON CONFLICT (symbol, day) DO NOTHING", rows)) {
      n += Math.max(r, 0);
    }
    return n;
  }

  /** the euro prices of an asset by day, from the cheapest route; {@code quotes}: those of the quote coins (reused) */
  Map<LocalDate, BigDecimal> euroPrices(String asset, LocalDate from, LocalDate to, Map<String, Known> quotes) {
    boolean quote = QUOTES.contains(asset);
    LocalDate wantFrom = from;
    LocalDate wantTo = to;
    if (quote) {
      Known k = quotes.get(asset);
      if (k != null && !k.from().isAfter(from) && !k.to().isBefore(to)) {
        return k.prices().subMap(from, true, to, true);
      }
      if (k != null) {
        // one read over both ranges
        from = k.from().isBefore(from) ? k.from() : from;
        to = k.to().isAfter(to) ? k.to() : to;
      }
    }
    TreeMap<LocalDate, BigDecimal> out = new TreeMap<>();
    if (asset.equals("USDT")) {
      // EURUSDT: USDT for one euro
      candles("EURUSDT", from, to).forEach((d, p) -> out.put(d, BigDecimal.ONE.divide(p, 10, RoundingMode.HALF_UP)));
    } else {
      Map<LocalDate, BigDecimal> direct = candles(asset + "EUR", from, to);
      out.putAll(direct);
      if (direct.isEmpty()) {
        for (String q : QUOTES) {
          if (q.equals(asset)) {
            continue;
          }
          Map<LocalDate, BigDecimal> pair = candles(asset + q, from, to);
          if (pair.isEmpty()) {
            continue;
          }
          Map<LocalDate, BigDecimal> quoteEuro = euroPrices(q, from, to, quotes);
          pair.forEach((d, p) -> {
            BigDecimal e = quoteEuro.get(d);
            if (e != null) {
              out.put(d, p.multiply(e).setScale(10, RoundingMode.HALF_UP));
            }
          });
          break;
        }
      }
      if (out.isEmpty() && USD_STABLE.contains(asset)) {
        out.putAll(euroPrices("USDT", from, to, quotes));
      }
      if (out.isEmpty()) {
        out.putAll(coinbase(asset, from, to));
      }
    }
    if (quote) {
      quotes.put(asset, new Known(from, to, out));
    }
    return out.subMap(wantFrom, true, wantTo, true);
  }

  /** the daily close of a Binance pair, from..to; empty when the pair does not exist or Binance does not answer */
  Map<LocalDate, BigDecimal> candles(String symbol, LocalDate from, LocalDate to) {
    TreeMap<LocalDate, BigDecimal> out = new TreeMap<>();
    long start = from.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    long end = to.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    while (start <= end) {
      String url = binance + "/api/v3/klines?symbol=" + symbol + "&interval=1d&startTime=" + start + "&endTime=" + end
          + "&limit=1000";
      Reply r = call(url, true);
      if (r.status() != 200) {
        // 400 with -1121: no such pair, the usual answer while looking for a route; anything else is logged
        if (!(r.status() == 400 && invalidSymbol(r.body()))) {
          log.info("Crypto history: HTTP {} for {}: {}", r.status(), request(url), shorten(r.body(), 160));
        }
        return out;
      }
      TreeMap<LocalDate, BigDecimal> page = klines(r.body());
      if (page.isEmpty()) {
        return out;
      }
      out.putAll(page);
      start = page.lastKey().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + DAY_MS;
      pause(300);
    }
    return out;
  }

  /** Binance klines: [[open time ms, open, high, low, close, ...], ...]: the close of each day */
  static TreeMap<LocalDate, BigDecimal> klines(String body) {
    TreeMap<LocalDate, BigDecimal> out = new TreeMap<>();
    JsonNode rows = JSON.readTree(body);
    if (rows == null || !rows.isArray()) {
      return out;
    }
    for (JsonNode r : rows) {
      LocalDate day = Instant.ofEpochMilli(r.get(0).asLong()).atZone(ZoneOffset.UTC).toLocalDate();
      out.put(day, new BigDecimal(r.get(4).asString()));
    }
    return out;
  }

  static boolean invalidSymbol(String body) {
    if (body == null || body.isBlank()) {
      return false;
    }
    try {
      JsonNode n = JSON.readTree(body);
      return n != null && n.has("code") && n.get("code").asInt() == -1121;
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** Coinbase daily candles of {asset}-EUR (300 a call): [[time s, low, high, open, close, volume], ...] */
  Map<LocalDate, BigDecimal> coinbase(String asset, LocalDate from, LocalDate to) {
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    for (LocalDate start = from; !start.isAfter(to); start = start.plusDays(300)) {
      LocalDate end = start.plusDays(299).isAfter(to) ? to : start.plusDays(299);
      String url = coinbase + "/products/" + asset + "-EUR/candles?granularity=86400&start=" + start
          + "T00:00:00Z&end=" + end + "T00:00:00Z";
      Reply r = call(url, false);
      if (r.status() != 200) {
        // 404: no such product, the usual answer for a coin it does not list
        if (r.status() != 404) {
          log.info("Crypto history: HTTP {} for {}: {}", r.status(), request(url), shorten(r.body(), 160));
        }
        return out;
      }
      out.putAll(coinbaseCandles(r.body()));
      pause(300);
    }
    return out;
  }

  static Map<LocalDate, BigDecimal> coinbaseCandles(String body) {
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    JsonNode rows = JSON.readTree(body);
    if (rows == null || !rows.isArray()) {
      return out;
    }
    for (JsonNode r : rows) {
      out.put(Instant.ofEpochSecond(r.get(0).asLong()).atZone(ZoneOffset.UTC).toLocalDate(), r.get(4).decimalValue());
    }
    return out;
  }

  /**
   * One request, called again when the source is busy (429) or failing (5xx, no answer), waiting what it asks or a bit
   * more each time; still busy after {@value #TRIES} calls: {@link Unavailable}. Binance 418 (banned): {@link Refused}.
   * Any other answer is returned as it is.
   */
  Reply call(String url, boolean binanceRules) {
    Reply r = null;
    for (int i = 0; i < TRIES; i++) {
      r = get.apply(url);
      if (binanceRules && r.status() == 418) {
        throw new Refused("HTTP 418 for " + request(url));
      }
      boolean busy = r.status() == 429 || r.status() >= 500 || r.status() < 0;
      if (!busy) {
        return r;
      }
      if (i < TRIES - 1) {
        long waitS = r.retryAfter() > 0 ? Math.min(r.retryAfter(), MAX_WAIT_S) : 2L << i;
        log.info("Crypto history: HTTP {} for {}, again in {} s", r.status(), request(url), waitS);
        pause(waitS * 1000);
      }
    }
    throw new Unavailable("HTTP " + r.status() + " for " + request(url));
  }

  /** the request without the host (public market data: nothing secret in it) */
  static String request(String url) {
    URI u = URI.create(url);
    return u.getHost() + u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
  }

  static String shorten(String s, int max) {
    if (s == null) {
      return "";
    }
    String one = s.replaceAll("\\s+", " ").trim();
    return one.length() <= max ? one : one.substring(0, max);
  }

  private Reply fetch(String url) {
    try {
      HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
          .header("Accept", "application/json").header("User-Agent", "money-manage").GET().build(),
          HttpResponse.BodyHandlers.ofString());
      long retryAfter = r.headers().firstValue("Retry-After").map(v -> {
        try {
          return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
          return 0L;
        }
      }).orElse(0L);
      return new Reply(r.statusCode(), r.body(), retryAfter);
    } catch (java.io.IOException e) {
      return new Reply(-1, e.getClass().getSimpleName(), 0);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Unavailable("interrupted");
    }
  }

  private void pause(long ms) {
    if (!pauses) {
      return;
    }
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Unavailable("interrupted");
    }
  }
}
