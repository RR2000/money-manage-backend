package com.rondinella.moneymanageapi.fx;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ECB history file (a recorded, shortened copy) and the conversion to euro; no service is called. */
class FxRatesTests {

  static final String HISTORY = String.join("\n",
      "Date,USD,NOK,CYP,",
      "2026-12-01,1.0432,11.7215,N/A,",
      "2026-11-27,1.0410,11.6900,N/A,",
      "2022-01-03,1.1355,10.0045,N/A,");

  private static void same(String expected, BigDecimal actual) {
    assertEquals(0, new BigDecimal(expected).compareTo(actual), expected + " != " + actual);
  }

  @Test
  void theHistoryFileAndTheEuroOfADay() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("eurofxref-hist.csv"));
      zip.write(HISTORY.getBytes(StandardCharsets.UTF_8));
    }
    var rates = FxRates.parse(FxRates.unzip(bytes.toByteArray()));
    assertEquals(3, rates.get("NOK").size());
    assertFalse(rates.containsKey("CYP"), "a currency with no rate at all");
    FxRates.Table t = new FxRates.Table(rates);
    // 1172.15 NOK on 1 Dec 2026 = 100 EUR; on a Sunday the Friday's rate
    same("100.00", t.toEuro(new BigDecimal("1172.15"), "NOK", LocalDate.of(2026, 12, 1)));
    same("11.6900", t.perEuro("NOK", LocalDate.of(2026, 11, 29)));
    // before the first rate: the first one; euro is euro; a currency without rates: nothing
    same("10.0045", t.perEuro("NOK", LocalDate.of(2021, 6, 1)));
    same("5", t.toEuro(new BigDecimal("5"), "EUR", LocalDate.of(2026, 1, 1)));
    assertNull(t.toEuro(BigDecimal.TEN, "XYZ", LocalDate.of(2026, 1, 1)));
    assertTrue(t.knows("nok"));
    assertFalse(t.knows("XYZ"));
  }
}
