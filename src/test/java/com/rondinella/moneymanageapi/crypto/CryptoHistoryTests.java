package com.rondinella.moneymanageapi.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The past prices from recorded answers of the public market data (no service is called). */
class CryptoHistoryTests {

  // 2025-01-01 and 2025-01-02 in ms (UTC)
  private static final String D1 = "1735689600000";
  private static final String D2 = "1735776000000";

  private static String klines(String close1, String close2) {
    return "[[" + D1 + ",\"0\",\"0\",\"0\",\"" + close1 + "\",\"0\"],[" + D2 + ",\"0\",\"0\",\"0\",\"" + close2 + "\",\"0\"]]";
  }

  private static CryptoHistory history(Map<String, String> answers) {
    CryptoHistory h = new CryptoHistory(null, "B", "C", false);
    h.pauses = false;
    h.get = url -> answers.entrySet().stream().filter(e -> url.contains(e.getKey())).map(Map.Entry::getValue)
        .findFirst().orElse(null);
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
    Map<String, Map<LocalDate, BigDecimal>> found = new HashMap<>();
    same("11", h.euroPrices("AAA", from, to, found).get(to));
    // BBB in USDT, and a USDT is worth 1 / EURUSDT euro: 2 / 1.25 = 1.6, 4 / 1.0 = 4
    same("1.6", h.euroPrices("BBB", from, to, found).get(from));
    same("4", h.euroPrices("BBB", from, to, found).get(to));
    // a USD stablecoin without pairs: as USDT
    same("0.8", h.euroPrices("USDC", from, to, found).get(from));
    // not on Binance: Coinbase EUR
    same("7.0", h.euroPrices("CCC", from, to, found).get(from));
    // nowhere: nothing (its own trades will price it)
    assertTrue(h.euroPrices("ZZZ", from, to, found).isEmpty());
  }

  @Test
  void theCloseOfEachDay() {
    Map<LocalDate, BigDecimal> days = CryptoHistory.klines(klines("1.5", "2.5"));
    assertEquals(2, days.size());
    same("2.5", days.get(LocalDate.of(2025, 1, 2)));
    assertTrue(CryptoHistory.klines("{\"code\":-1121,\"msg\":\"Invalid symbol.\"}").isEmpty());
  }
}
