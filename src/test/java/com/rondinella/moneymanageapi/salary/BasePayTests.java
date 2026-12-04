package com.rondinella.moneymanageapi.salary;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The monthly pay of the contract: the base pay lines, not holidays paid out, leave or arrears (made-up lines). */
class BasePayTests {

  private static PayslipLine line(PayslipPdf.Section section, String description, String earning) {
    PayslipLine l = new PayslipLine();
    l.setSection(section);
    l.setDescription(description);
    l.setCategory(PayslipPdf.category(section, description));
    l.setEarning(earning == null ? null : new BigDecimal(earning));
    return l;
  }

  @Test
  void onlyTheMonthlyPayCounts() {
    List<PayslipLine> lines = List.of(
        line(PayslipPdf.Section.PAY, "Retribuzione", "2100.00"),
        line(PayslipPdf.Section.PAY, "Festivita' non goduta", "80.77"),
        line(PayslipPdf.Section.PAY, "Festività n.goduta 4 Nov.", "80.77"),
        line(PayslipPdf.Section.PAY, "Arretrato retribuzione AC", "14.28"),
        line(PayslipPdf.Section.PAY, "Ferie godute", null),
        line(PayslipPdf.Section.PAY, "Straordinario 125%", "30.00"),
        line(PayslipPdf.Section.PAY, "Una Tantum (One Time Lump Sum)", "100.00"),
        line(PayslipPdf.Section.SOCIAL, "Retribuzione imponibile", "9.99"));
    assertEquals(0, new BigDecimal("2100.00").compareTo(Salary.basePay(lines)));
  }

  @Test
  void noBasePayLineIsZero() {
    assertEquals(0, BigDecimal.ZERO.compareTo(Salary.basePay(List.of(
        line(PayslipPdf.Section.PAY, "Tredicesima", "2000.00")))));
  }
}
