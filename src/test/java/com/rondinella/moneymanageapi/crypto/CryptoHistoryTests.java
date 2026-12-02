package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The past prices from recorded answers of the public market data (no service is called). */
class CryptoHistoryTests {

  // 2025-01-01 and 2025-01-02 in ms (UTC)
  private static final String D1 = "1735689600000";
  private static final String D2 = "1735776000000";
  private static final String INVALID = "{\"code\":-1121,\"msg\":\"Invalid symbol.\"}";

  private static String klines(String close1, String close2) {
    return "[[" + D1 + ",\"0\",\"0\",\"0\",\"" + close1 + "\",\"0\"],[" + D2 + ",\"0\",\"0\",\"0\",\"" + close2 + "\",\"0\"]]";
  }

  private static CryptoHistory history(Map<String, String> answers) {
    CryptoHistory h = new CryptoHistory(null, "https://b.test", "https://c.test", false);
    h.pauses = false;
    h.get = url -> answers.entrySet().stream().filter(e -> url.contains(e.getKey())).map(Map.Entry::getValue)
        .findFirst().map(body -> new CryptoHistory.Reply(200, body, 0))
        .orElse(url.startsWith("https://b.test") ? new CryptoHistory.Reply(400, INVALID, 0)
            : new CryptoHistory.Reply(404, "{\"message\":\"NotFound\"}", 0));
    return h;
  }

  /** answers in this order, whatever the url; counts the calls */
  private static CryptoHistory scripted(AtomicInteger calls, CryptoHistory.Reply... replies) {
    CryptoHistory h = new CryptoHistory(null, "https://b.test", "https://c.test", false);
    h.pauses = false;
    Deque<CryptoHistory.Reply> left = new ArrayDeque<>(List.of(replies));
    h.get = url -> {
      calls.incrementAndGet();
      return left.isEmpty() ? new CryptoHistory.Reply(200, "[]", 0) : left.poll();
    };
    return h;
  }

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  @Test
  void aPairWithEuroElseThroughUsdtElseCoinbase() {
    Map<String, String> answers = new HashMap<>();
    answers.put("symbol=AAAEUR&", klines("10", "11"));
    answers.put("symbol=BBBUSDT&", klines("2", "4"));
    answers.put("symbol=EURUSDT&", klines("1.25", "1.0"));
    answers.put("/products/CCC-EUR/candles", "[[1735776000,1,1,1,7.5,0],[1735689600,1,1,1,7.0,0]]");
    CryptoHistory h = history(answers);
    LocalDate from = LocalDate.of(2025, 1, 1);
    LocalDate to = LocalDate.of(2025, 1, 2);
    Map<String, CryptoHistory.Known> quotes = new HashMap<>();
    same("11", h.euroPrices("AAA", from, to, quotes).get(to));
    // BBB in USDT, and a USDT is worth 1 / EURUSDT euro: 2 / 1.25 = 1.6, 4 / 1.0 = 4
    same("1.6", h.euroPrices("BBB", from, to, quotes).get(from));
    same("4", h.euroPrices("BBB", from, to, quotes).get(to));
    // a USD stablecoin without pairs: as USDT
    same("0.8", h.euroPrices("USDC", from, to, quotes).get(from));
    // not on Binance: Coinbase EUR
    same("7.0", h.euroPrices("CCC", from, to, quotes).get(from));
    // nowhere: nothing (its own trades will price it)
    assertTrue(h.euroPrices("ZZZ", from, to, quotes).isEmpty());
    // only the quote coins are kept in memory
    assertEquals(List.of("USDT"), List.copyOf(quotes.keySet()));
  }

  @Test
  void aQuoteCoinIsReadOnceForTheRangeAsked() {
    Map<String, String> answers = new HashMap<>();
    answers.put("symbol=EURUSDT&", klines("1.25", "1.0"));
    AtomicInteger calls = new AtomicInteger();
    CryptoHistory h = history(answers);
    var real = h.get;
    h.get = url -> {
      calls.incrementAndGet();
      return real.apply(url);
    };
    LocalDate from = LocalDate.of(2025, 1, 1);
    LocalDate to = LocalDate.of(2025, 1, 2);
    Map<String, CryptoHistory.Known> quotes = new HashMap<>();
    h.euroPrices("USDT", from, to, quotes);
    int first = calls.get();
    // a range inside the one read: no call, only that range
    Map<LocalDate, BigDecimal> one = h.euroPrices("USDT", to, to, quotes);
    assertEquals(first, calls.get());
    assertEquals(1, one.size());
  }

  @Test
  void theCloseOfEachDay() {
    Map<LocalDate, BigDecimal> days = CryptoHistory.klines(klines("1.5", "2.5"));
    assertEquals(2, days.size());
    same("2.5", days.get(LocalDate.of(2025, 1, 2)));
    assertTrue(CryptoHistory.klines(INVALID).isEmpty());
    assertTrue(CryptoHistory.invalidSymbol(INVALID));
    assertTrue(!CryptoHistory.invalidSymbol("{\"code\":-1100,\"msg\":\"Illegal characters\"}"));
  }

  @Test
  void aBusySourceIsCalledAgainThenWaitsForTheNextRun() {
    AtomicInteger calls = new AtomicInteger();
    CryptoHistory h = scripted(calls, new CryptoHistory.Reply(429, "", 1), new CryptoHistory.Reply(200, klines("1", "2"), 0));
    assertEquals(2, h.candles("AAAEUR", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 2)).size());
    assertEquals(2, calls.get()); // 429, then the page (the range ends with it)

    AtomicInteger again = new AtomicInteger();
    CryptoHistory down = scripted(again, new CryptoHistory.Reply(503, "", 0), new CryptoHistory.Reply(500, "", 0),
        new CryptoHistory.Reply(-1, "HttpTimeoutException", 0));
    CryptoHistory.Unavailable e = assertThrows(CryptoHistory.Unavailable.class,
        () -> down.candles("AAAEUR", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 2)));
    assertEquals(CryptoHistory.TRIES, again.get());
    // the request is in the message (what the run writes in the todo row and the log)
    assertTrue(e.getMessage().contains("b.test/api/v3/klines?symbol=AAAEUR"), e.getMessage());
  }

  @Test
  void aBanStopsTheRunAndOtherAnswersMeanNoPair() {
    CryptoHistory banned = scripted(new AtomicInteger(), new CryptoHistory.Reply(418, "", 600));
    assertThrows(CryptoHistory.Refused.class, () -> banned.candles("AAAEUR", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 2)));
    // a 400 that is not "invalid symbol" (bad range, bad parameter): logged, that route is skipped
    CryptoHistory bad = scripted(new AtomicInteger(), new CryptoHistory.Reply(400, "{\"code\":-1100}", 0));
    assertTrue(bad.candles("AAAEUR", LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 2)).isEmpty());
  }
}
