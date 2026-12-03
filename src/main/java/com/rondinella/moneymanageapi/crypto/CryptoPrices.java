package com.rondinella.moneymanageapi.crypto;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Prices of crypto in euro, one a day, shared by every user (public schema): read by the server from a public price
 * source (CoinGecko, the last 365 days of each asset) once a day, for the assets the users hold. Nothing else ever
 * calls a crypto service. The days without a stored price use the unit prices of the movements (see CryptoPortfolio).
 */
@Slf4j
@Service
public class CryptoPrices {

  public static final String DEFAULT_URL = "https://api.coingecko.com/api/v3";
  public static final String SOURCE = "CoinGecko";

  /** the ids of the price source of the common symbols; an unknown symbol is stored without one and not priced */
  static final Map<String, String> IDS = Map.ofEntries(
      Map.entry("BTC", "bitcoin"), Map.entry("ETH", "ethereum"), Map.entry("USDC", "usd-coin"),
      Map.entry("USDT", "tether"), Map.entry("DOT", "polkadot"), Map.entry("1INCH", "1inch"), Map.entry("SOL", "solana"),
      Map.entry("ADA", "cardano"), Map.entry("XRP", "ripple"), Map.entry("BNB", "binancecoin"),
      Map.entry("DOGE", "dogecoin"), Map.entry("LTC", "litecoin"), Map.entry("AVAX", "avalanche-2"),
      Map.entry("LINK", "chainlink"), Map.entry("ATOM", "cosmos"), Map.entry("ALGO", "algorand"),
      Map.entry("MATIC", "matic-network"), Map.entry("POL", "polygon-ecosystem-token"), Map.entry("XLM", "stellar"),
      // the BEP-20 tokens of the BSC wallets (BscBalances)
      Map.entry("BUSD", "binance-usd"), Map.entry("WBNB", "wbnb"), Map.entry("BTCB", "binance-bitcoin"),
      Map.entry("CAKE", "pancakeswap-token"));

  private static final JsonMapper JSON = JsonMapper.builder().build();
  /** between two assets */
  static final long PAUSE_MS = 8000;
  /** calls of one asset while the source answers 429 */
  static final int TRIES = 3;
  static final long MAX_WAIT_S = 120;

  private final JdbcTemplate jdbc;
  private final String url;
  private final boolean enabled;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();

  public CryptoPrices(JdbcTemplate jdbc, @Value("${app.crypto.prices.url:" + DEFAULT_URL + "}") String url,
                      @Value("${app.crypto.prices.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.url = url;
    this.enabled = enabled;
  }

  /**
   * the assets a user holds are priced from now on (an asset stored before without an id gets it when one is known);
   * how many are new or got their id
   */
  public int register(Collection<String> symbols) {
    int changed = 0;
    for (String s : symbols) {
      String symbol = s.toUpperCase(Locale.ROOT);
      changed += jdbc.update("INSERT INTO public.crypto_asset (symbol, source_id) VALUES (?, ?) ON CONFLICT (symbol) "
          + "DO UPDATE SET source_id = EXCLUDED.source_id "
          + "WHERE crypto_asset.source_id IS NULL AND EXCLUDED.source_id IS NOT NULL", symbol, IDS.get(symbol));
    }
    return changed;
  }

  /** an asset priced by this id of the price source (a token found by its contract); how many changed */
  public int register(String symbol, String id) {
    String s = symbol.toUpperCase(Locale.ROOT);
    return jdbc.update("INSERT INTO public.crypto_asset (symbol, source_id) VALUES (?, ?) ON CONFLICT (symbol) "
        + "DO UPDATE SET source_id = EXCLUDED.source_id "
        + "WHERE crypto_asset.source_id IS NULL AND EXCLUDED.source_id IS NOT NULL", s, id);
  }

  /** the last stored price of an asset on or before {@code day}; null: none */
  public BigDecimal lastPrice(String symbol, LocalDate day) {
    List<BigDecimal> rows = jdbc.query("SELECT eur FROM public.crypto_price WHERE symbol = ? AND day <= ? ORDER BY day DESC LIMIT 1",
        (rs, i) -> rs.getBigDecimal(1), symbol, Date.valueOf(day));
    return rows.isEmpty() ? null : rows.getFirst();
  }

  /** the stored prices of these assets, by day */
  public Map<String, NavigableMap<LocalDate, BigDecimal>> prices(Collection<String> symbols) {
    Map<String, NavigableMap<LocalDate, BigDecimal>> out = new HashMap<>();
    if (symbols.isEmpty()) {
      return out;
    }
    String marks = String.join(",", symbols.stream().map(s -> "?").toList());
    jdbc.query("SELECT symbol, day, eur FROM public.crypto_price WHERE symbol IN (" + marks + ")",
        rs -> {
          out.computeIfAbsent(rs.getString(1), k -> new TreeMap<>()).put(rs.getDate(2).toLocalDate(), rs.getBigDecimal(3));
        }, symbols.toArray());
    return out;
  }

  /** when the prices were last read and what went wrong, if anything */
  public record Status(String source, Instant fetchedAt, String lastError) {
  }

  public Status status() {
    List<Status> rows = jdbc.query("SELECT max(fetched_at), max(last_error) FROM public.crypto_asset",
        (rs, i) -> new Status(SOURCE, rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(), rs.getString(2)));
    return rows.isEmpty() ? new Status(SOURCE, null, null) : rows.getFirst();
  }

  @Scheduled(cron = "${app.crypto.prices.cron:0 50 5 * * *}", zone = "Europe/Rome")
  public void daily() {
    if (enabled && running.compareAndSet(false, true)) {
      try {
        refreshAll();
      } finally {
        running.set(false);
      }
    }
  }

  /** after an import: the prices of the new assets now, in the background (only where prices are read at all) */
  public void refreshInBackground() {
    // one run at a time: two runs together would double the calls the free source counts
    if (enabled && running.compareAndSet(false, true)) {
      Thread.ofVirtual().name("crypto-prices").start(() -> {
        try {
          refreshAll();
        } catch (RuntimeException e) {
          log.warn("Crypto prices: {}", e.getClass().getSimpleName());
        } finally {
          running.set(false);
        }
      });
    }
  }

  /** every asset with an id of the price source: its last 365 days; a failure leaves the stored prices as they are */
  public int refreshAll() {
    int stored = 0;
    List<String[]> assets = jdbc.query("SELECT symbol, source_id FROM public.crypto_asset WHERE source_id IS NOT NULL",
        (rs, i) -> new String[] {rs.getString(1), rs.getString(2)});
    for (String[] a : assets) {
      String error = null;
      try {
        HttpResponse<String> r = null;
        for (int i = 0; i < TRIES; i++) {
          r = http.send(HttpRequest.newBuilder(URI.create(url + "/coins/" + a[1]
                  + "/market_chart?vs_currency=eur&days=365&interval=daily")).timeout(Duration.ofSeconds(30))
              .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
          if (r.statusCode() != 429 || i == TRIES - 1) {
            break;
          }
          // busy (the free plan counts the calls of a minute): wait what it asks, else a minute, then again
          long waitS = Math.min(MAX_WAIT_S, retryAfter(r.headers().firstValue("Retry-After").orElse(null)));
          log.info("Crypto prices of {}: HTTP 429, again in {} s", a[0], waitS);
          Thread.sleep(waitS * 1000);
        }
        if (r.statusCode() != 200) {
          error = "HTTP_" + r.statusCode();
        } else {
          Map<LocalDate, BigDecimal> days = parse(r.body());
          days.forEach((day, eur) -> jdbc.update("INSERT INTO public.crypto_price (symbol, day, eur) VALUES (?, ?, ?) "
              + "ON CONFLICT (symbol, day) DO UPDATE SET eur = EXCLUDED.eur", a[0], Date.valueOf(day), eur));
          stored += days.size();
        }
        // the free source allows a few calls a minute (2.5 s apart it answered 429 after 6 assets, 03/12)
        Thread.sleep(PAUSE_MS);
      } catch (IOException e) {
        error = "UNREACHABLE";
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        error = "UNREACHABLE";
      } catch (RuntimeException e) {
        error = "BAD_DATA";
      }
      jdbc.update("UPDATE public.crypto_asset SET last_attempt = now(), last_error = ?"
          + (error == null ? ", fetched_at = now()" : "") + " WHERE symbol = ?", error, a[0]);
      if (error != null) {
        log.warn("Crypto prices of {}: {}", a[0], error);
      }
    }
    return stored;
  }

  /** seconds from a Retry-After header (a number of seconds); a minute when it is missing or not a number */
  static long retryAfter(String header) {
    if (header != null) {
      try {
        long s = Long.parseLong(header.trim());
        if (s > 0) {
          return s;
        }
      } catch (NumberFormatException e) {
        // an HTTP date: wait the default
      }
    }
    return 60;
  }

  /** {"prices": [[ms, eur], ...]}: the last price of each day (UTC) */
  static Map<LocalDate, BigDecimal> parse(String body) {
    JsonNode prices = JSON.readTree(body).get("prices");
    Map<LocalDate, BigDecimal> out = new TreeMap<>();
    if (prices == null || !prices.isArray()) {
      throw new IllegalArgumentException("no prices");
    }
    for (JsonNode p : prices) {
      LocalDate day = Instant.ofEpochMilli(p.get(0).asLong()).atZone(ZoneOffset.UTC).toLocalDate();
      out.put(day, p.get(1).decimalValue().setScale(10, RoundingMode.HALF_UP));
    }
    return out;
  }
}
