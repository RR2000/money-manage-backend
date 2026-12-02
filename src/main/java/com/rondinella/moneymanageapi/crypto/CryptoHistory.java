package com.rondinella.moneymanageapi.crypto;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
 *   <li>A few calls a second at most.</li>
 * </ul>
 */
@Slf4j
@Service
public class CryptoHistory {

  public static final String BINANCE_URL = "https://data-api.binance.vision";
  public static final String COINBASE_URL = "https://api.exchange.coinbase.com";
  static final List<String> QUOTES = List.of("USDT", "BTC", "ETH", "BNB");
  static final Set<String> USD_STABLE = Set.of("USDT", "USDC", "BUSD", "FDUSD", "TUSD", "USDP", "DAI");
  private static final long DAY_MS = 86_400_000L;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcTemplate jdbc;
  private final String binance;
  private final String coinbase;
  private final boolean enabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  /** a GET: the body, or null when the answer is not 200 (tests give their recorded answers) */
  Function<String, String> get = this::fetch;
  /** a short pause between calls (not in the tests) */
  boolean pauses = true;

  public CryptoHistory(JdbcTemplate jdbc, @Value("${app.crypto.history.binance-url:" + BINANCE_URL + "}") String binance,
                       @Value("${app.crypto.history.coinbase-url:" + COINBASE_URL + "}") String coinbase,
                       @Value("${app.crypto.prices.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.binance = binance;
    this.coinbase = coinbase;
    this.enabled = enabled;
  }

  /** in the background: the past prices of these assets from their first day on (only where prices are read at all) */
  public void backfillInBackground(Map<String, LocalDate> firstDays) {
    if (!enabled || firstDays.isEmpty()) {
      return;
    }
    Thread.ofVirtual().name("crypto-history").start(() -> {
      try {
        int n = backfill(firstDays, LocalDate.now(ZoneOffset.UTC));
        log.info("Crypto history: {} daily prices stored", n);
      } catch (RuntimeException e) {
        log.warn("Crypto history: {}", e.getClass().getSimpleName());
      }
    });
  }

  /** the past prices of each asset from its first day to {@code today}; how many days were stored */
  public int backfill(Map<String, LocalDate> firstDays, LocalDate today) {
    int stored = 0;
    Map<String, Map<LocalDate, BigDecimal>> euro = new HashMap<>();
    for (Map.Entry<String, LocalDate> e : new TreeMap<>(firstDays).entrySet()) {
      String asset = e.getKey().toUpperCase(Locale.ROOT);
      if (asset.equals(CryptoPortfolio.EURO)) {
        continue;
      }
      Map<LocalDate, BigDecimal> days = euroPrices(asset, e.getValue(), today, euro);
      for (Map.Entry<LocalDate, BigDecimal> d : days.entrySet()) {
        stored += jdbc.update("INSERT INTO public.crypto_price (symbol, day, eur) VALUES (?, ?, ?) ON CONFLICT (symbol, day) DO NOTHING",
            asset, Date.valueOf(d.getKey()), d.getValue());
      }
      jdbc.update("INSERT INTO public.crypto_asset (symbol, source_id) VALUES (?, NULL) ON CONFLICT (symbol) DO NOTHING", asset);
      if (days.isEmpty()) {
        log.info("Crypto history: no past prices for {}", asset);
      }
    }
    return stored;
  }

  /** the euro prices of an asset by day, from the cheapest route; {@code euro}: what was found already (reused) */
  Map<LocalDate, BigDecimal> euroPrices(String asset, LocalDate from, LocalDate to, Map<String, Map<LocalDate, BigDecimal>> euro) {
    Map<LocalDate, BigDecimal> known = euro.get(asset);
    if (known != null) {
      return known;
    }
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    if (asset.equals("USDT")) {
      // EURUSDT: USDT for one euro
      candles("EURUSDT", from, to).forEach((d, p) -> out.put(d, BigDecimal.ONE.divide(p, 10, RoundingMode.HALF_UP)));
    } else {
      Map<LocalDate, BigDecimal> direct = candles(asset + "EUR", from, to);
      out.putAll(direct);
      if (direct.isEmpty()) {
        for (String quote : QUOTES) {
          Map<LocalDate, BigDecimal> pair = candles(asset + quote, from, to);
          if (pair.isEmpty()) {
            continue;
          }
          Map<LocalDate, BigDecimal> quoteEuro = euroPrices(quote, from, to, euro);
          pair.forEach((d, p) -> {
            BigDecimal q = quoteEuro.get(d);
            if (q != null) {
              out.put(d, p.multiply(q).setScale(10, RoundingMode.HALF_UP));
            }
          });
          break;
        }
      }
      if (out.isEmpty() && USD_STABLE.contains(asset)) {
        out.putAll(euroPrices("USDT", from, to, euro));
      }
      if (out.isEmpty()) {
        out.putAll(coinbase(asset, from, to));
      }
    }
    euro.put(asset, out);
    return out;
  }

  /** the daily close of a Binance pair, from..to; empty when the pair does not exist or Binance does not answer */
  Map<LocalDate, BigDecimal> candles(String symbol, LocalDate from, LocalDate to) {
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    long start = from.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    long end = to.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    while (start <= end) {
      String body = get.apply(binance + "/api/v3/klines?symbol=" + symbol + "&interval=1d&startTime=" + start
          + "&endTime=" + end + "&limit=1000");
      if (body == null) {
        return out;
      }
      Map<LocalDate, BigDecimal> page = klines(body);
      if (page.isEmpty()) {
        return out;
      }
      out.putAll(page);
      start = ((TreeMap<LocalDate, BigDecimal>) page).lastKey().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + DAY_MS;
      pause();
    }
    return out;
  }

  /** Binance klines: [[open time ms, open, high, low, close, ...], ...]: the close of each day */
  static Map<LocalDate, BigDecimal> klines(String body) {
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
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

  /** Coinbase daily candles of {asset}-EUR (300 a call): [[time s, low, high, open, close, volume], ...] */
  Map<LocalDate, BigDecimal> coinbase(String asset, LocalDate from, LocalDate to) {
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    for (LocalDate start = from; !start.isAfter(to); start = start.plusDays(300)) {
      LocalDate end = start.plusDays(299).isAfter(to) ? to : start.plusDays(299);
      String body = get.apply(coinbase + "/products/" + asset + "-EUR/candles?granularity=86400&start=" + start
          + "T00:00:00Z&end=" + end + "T00:00:00Z");
      if (body == null) {
        return out;
      }
      out.putAll(coinbaseCandles(body));
      pause();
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

  private String fetch(String url) {
    try {
      HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
          .header("Accept", "application/json").header("User-Agent", "money-manage").GET().build(),
          HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() != 200) {
        log.info("Crypto history: HTTP {} from {}", r.statusCode(), URI.create(url).getHost());
        return null;
      }
      return r.body();
    } catch (java.io.IOException e) {
      log.warn("Crypto history: {} unreachable", URI.create(url).getHost());
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }

  private void pause() {
    if (!pauses) {
      return;
    }
    try {
      Thread.sleep(300);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
