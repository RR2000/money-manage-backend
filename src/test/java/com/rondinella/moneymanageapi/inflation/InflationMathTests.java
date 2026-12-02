package com.rondinella.moneymanageapi.inflation;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The rates from a fixed index, and the JSON-stat of Eurostat read. */
class InflationMathTests {

  @Test
  void yearlyRatesAndTheDefault() {
    NavigableMap<YearMonth, Double> idx = new TreeMap<>();
    idx.put(YearMonth.of(2016, 10), 100.0);
    idx.put(YearMonth.of(2025, 10), 121.0);
    idx.put(YearMonth.of(2026, 10), 124.63);
    assertEquals(new BigDecimal("3.00"), Inflation.yearly(idx, YearMonth.of(2025, 10), YearMonth.of(2026, 10)));
    assertEquals(new BigDecimal("2.23"), Inflation.yearly(idx, YearMonth.of(2016, 10), YearMonth.of(2026, 10)));
    assertNull(Inflation.yearly(idx, YearMonth.of(2010, 1), YearMonth.of(2026, 10)));
    assertEquals(new BigDecimal("2.2"), Inflation.defaultRate(new BigDecimal("2.23")));
    assertEquals(Inflation.FALLBACK_RATE, Inflation.defaultRate(null));
  }

  @Test
  void jsonStatIsRead() {
    String body = "{\"updated\":\"2026-12-01T11:00:00+0100\",\"value\":{\"0\":67.5,\"1\":67.8},"
        + "\"dimension\":{\"time\":{\"category\":{\"index\":{\"1996-01\":0,\"1996-02\":1,\"1996-03\":2}}}}}";
    Inflation.Parsed p = Inflation.parse(body);
    assertEquals(2, p.values().size());
    assertEquals(67.8, p.values().get(YearMonth.of(1996, 2)));
    assertEquals("2026-12-01T10:00:00Z", p.updated().toString());
  }
}
