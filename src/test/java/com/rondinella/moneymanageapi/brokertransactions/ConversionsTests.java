package com.rondinella.moneymanageapi.brokertransactions;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Made-up executions: which pairs are conversions. */
class ConversionsTests {

  private static long next = 1;

  private static BrokerTransaction row(String at, String isin, String quantity, String price, String fee, String order) {
    BrokerTransaction t = new BrokerTransaction();
    t.setId(next++);
    t.setDatetime(Timestamp.valueOf(LocalDateTime.parse(at)));
    t.setIsin(isin);
    t.setQuantity(new BigDecimal(quantity));
    t.setStockPrice(new BigDecimal(price));
    t.setFee(fee == null ? null : new BigDecimal(fee));
    t.setOrderId(order);
    return t;
  }

  @Test
  void aProductChangeOnTheSameIsinIsAConversion() {
    BrokerTransaction out = row("2023-12-06T00:00", "IE0000000011", "-37", "50.9058", "0", null);
    BrokerTransaction in = row("2023-12-06T00:00", "IE0000000011", "37", "50.9058", "0", null);
    List<Conversions.Pair> pairs = Conversions.find(List.of(out, in));
    assertEquals(1, pairs.size());
    assertSame(out, pairs.getFirst().out());
    assertSame(in, pairs.getFirst().in());
  }

  @Test
  void aMergerIntoAnotherIsinWithOtherUnitsIsAConversion() {
    // 100 units of the old fund become 25 of the new one, worth the same (within the broker's rounding)
    BrokerTransaction out = row("2022-03-04T00:00", "FR0000000033", "-100", "20.00", null, "");
    BrokerTransaction in = row("2022-03-04T00:00", "LU0000000044", "25", "80.05", null, null);
    BrokerTransaction other = row("2022-03-04T00:00", "LU0000000055", "1", "3000", null, null);
    List<Conversions.Pair> pairs = Conversions.find(List.of(out, other, in));
    assertEquals(1, pairs.size());
    assertSame(in, pairs.getFirst().in());
  }

  @Test
  void aRealSaleAndPurchaseAreNot() {
    // an order, a fee or a time of the day: a trade
    List<BrokerTransaction> trades = List.of(
        row("2024-05-02T10:15", "IE0000000011", "-10", "50", "0", null),
        row("2024-05-02T10:15", "IE0000000022", "5", "100", "0", null),
        row("2024-05-03T00:00", "IE0000000011", "-10", "50", "1", null),
        row("2024-05-03T00:00", "IE0000000022", "5", "100", "0", null),
        row("2024-05-04T00:00", "IE0000000011", "-10", "50", "0", "order-1"),
        row("2024-05-04T00:00", "IE0000000022", "5", "100", "0", null),
        // the same day but worth a lot more
        row("2024-05-05T00:00", "IE0000000011", "-10", "50", "0", null),
        row("2024-05-05T00:00", "IE0000000022", "5", "120", "0", null));
    assertEquals(List.of(), Conversions.find(trades));
  }
}
