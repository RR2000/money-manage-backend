package com.rondinella.moneymanageapi.transfers;

import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferKind;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferReason;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The detection on movements written the way the banks write them (a Revolut account and an Italian bank account).
 * Made-up people, amounts and codes only.
 */
class TransferDetectorTests {

  private static final String REV = "Revolut";
  private static final String BANK = "Banca Esempio";

  private final List<TransferDetector.Row> rows = new ArrayList<>();

  private long add(String account, String day, String description, String amount) {
    long id = rows.size() + 1;
    rows.add(new TransferDetector.Row(id, account, LocalDateTime.parse(day + "T10:00:00"), description,
        new BigDecimal(amount), "EUR", false, null, false));
    return id;
  }

  private TransferDetector.Result detect(TransferDetector.Rule... rules) {
    return TransferDetector.detect(rows, List.of(rules));
  }

  private static void is(TransferDetector.Result r, long id, TransferKind kind, TransferReason reason) {
    TransferDetector.Decision d = r.decisions().get(id);
    assertEquals(kind, d.kind(), "kind of " + id);
    assertEquals(reason, d.reason(), "reason of " + id);
  }

  private static void spending(TransferDetector.Result r, long id) {
    assertNull(r.decisions().get(id).kind(), "not a transfer: " + id);
  }

  @Test
  void theCounterpartyAsTheBanksWriteIt() {
    assertEquals("mario esempio", TransferDetector.counterparty("Sent from Revolut To Mario Esempio"));
    assertEquals("instant access savings", TransferDetector.counterparty("Mario Esempio From Instant Access Savings"));
    assertEquals("eur mb:0a1b2c3d-1111-2222-3333-444455556666",
        TransferDetector.counterparty("To EUR MB:0a1b2c3d-1111-2222-3333-444455556666"));
    assertEquals("stichting degiro", TransferDetector.counterparty("Mario Esempio To Stichting Degiro"));
    assertEquals("mario esempio", TransferDetector.counterparty("ACCR. BEU COD.DISP.: 0126091500000001 CASH NOTPROVIDED "
        + "Assicurazione casa Bonifico a Vostro favore disposto da: MITT.: Mario Esempio BENEF.: MARIO ESEMPIO"));
    assertEquals("flatexdegiro bank ag", TransferDetector.counterparty("BEU INTERN BANK 0125112700000001 NOTPROVIDED "
        + "BS30000000000000S900000000 Bonifico da Voi disposto a favore di: flatexDEGIRO Bank AG"));
    assertEquals("esempio giuseppe rossi anna", TransferDetector.counterparty("Restituzione rata prestito del 14/01/2026 "
        + "a favore di Rossi Anna e Esempio Giuseppe Payment from Esempio Giuseppe  Rossi Anna"));
    assertNull(TransferDetector.counterparty("PAGAMENTO POS EFFETTUATO IL 22/06/2025 MEDIANTE LA CARTA 5167 XXXX "
        + "PRESSO Supermercato Centrale"));
    assertNull(TransferDetector.counterparty("Top-Up by *1234"));
    assertEquals("mario esempio", TransferDetector.nameOf("mario esempio"));
    assertNull(TransferDetector.nameOf("eur mb:0a1b"));
  }

  @Test
  void theInterestOfASavingsPocketIsIncomeItsDepositsAreTransfers() {
    long deposit = add("Deposito", "2025-07-08", "Deposit to 'Instant Access Savings'", "11500");
    long withdrawal = add("Deposito", "2025-07-10", "Withdrawal from 'Instant Access Savings'", "-1000");
    long interest = add("Deposito", "2025-07-09", "Net Interest Paid to 'Instant Access Savings' for Jul 9, 2025", "0.35");
    TransferDetector.Result r = detect();
    is(r, deposit, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, withdrawal, TransferKind.OWN, TransferReason.SAVINGS);
    spending(r, interest);
  }

  @Test
  void ownAccountsSavingsBrokersAndTheUserHimself() {
    // between the two accounts, same day and a day apart: pairs, and the name on both sides is the user's
    long sentOut = add(REV, "2026-08-15", "Sent from Revolut To Mario Esempio", "-100");
    long sentIn = add(BANK, "2026-08-15", "ACCR BON ISTANT COD. DISP.: 0126081600000001 CASH NOTPROVIDED Sent from Revolut "
        + "Bonifico a Vostro favore disposto da: MITT.: Mario Esempio BENEF.: MARIO ESEMPIO", "100");
    long houseOut = add(REV, "2026-09-14", "Assicurazione casa To Mario Esempio", "-30.03");
    long houseIn = add(BANK, "2026-09-15", "ACCR. BEU COD.DISP.: 0126091500000002 CASH NOTPROVIDED Assicurazione casa "
        + "Bonifico a Vostro favore disposto da: MITT.: Mario Esempio BENEF.: MARIO ESEMPIO", "30.03");
    // to himself, the other side not in the data: his name
    long self = add(REV, "2026-07-10", "Mario Esempio To Mario Esempio", "-1000");
    // savings pocket and money box
    long toSavings = add(REV, "2026-09-01", "To Instant Access Savings", "-500");
    long fromSavings = add(REV, "2026-09-28", "Mario Esempio From Instant Access Savings", "1000");
    long box = add(REV, "2026-09-26", "To EUR MB:0a1b2c3d-1111-2222-3333-444455556666", "-600");
    long pocketBack = add(REV, "2026-05-03", "Assicurazione AB123CD To EUR", "462.71");
    // broker, out and back, also with his name as the reference
    long degiroBank = add(BANK, "2025-11-28", "BEU INTERN BANK 0125112700000001 NOTPROVIDED BS30000000000000S900000000 "
        + "Bonifico da Voi disposto a favore di: flatexDEGIRO Bank AG", "-1000");
    long degiroRev = add(REV, "2026-01-27", "Mario Esempio To Stichting Degiro", "-1000");
    long degiroBack = add(REV, "2026-01-30", "BP700000-Terugstorting Payment from Stichting Degiro", "1000");
    // spending and income that stay so
    long parents = add(REV, "2026-09-30", "Restituzione rata prestito del 14/01/2026 a favore di Rossi Anna e Esempio "
        + "Giuseppe Payment from Esempio Giuseppe  Rossi Anna", "448.76");
    long wallet = add(REV, "2026-09-02", "Satispay app top-up Satispay Europe S.A.", "-50");
    long condo = add(REV, "2025-07-01", "Mario Esempio - 06-2025 To Condominio Via Roma", "-300");
    long salary = add(REV, "2026-09-24", "EMOLUMENTI SETTEMBRE 2026 Payment from Ditta Esempio S.r.l.", "1860.43");
    long shop = add(BANK, "2026-09-15", "PAGAMENTO POS EFFETTUATO IL 15/09/2026 PRESSO Supermercato Centrale", "-30.03");

    TransferDetector.Result r = detect();
    is(r, sentOut, TransferKind.OWN, TransferReason.PAIR);
    is(r, sentIn, TransferKind.OWN, TransferReason.PAIR);
    assertEquals(sentIn, r.decisions().get(sentOut).pair());
    assertEquals(List.of("mario esempio"), r.ownNames());
    is(r, self, TransferKind.OWN, TransferReason.OWN_NAME);
    is(r, toSavings, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, fromSavings, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, box, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, pocketBack, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, degiroBank, TransferKind.INVESTMENT, TransferReason.BROKER);
    is(r, degiroRev, TransferKind.INVESTMENT, TransferReason.BROKER);
    is(r, degiroBack, TransferKind.INVESTMENT, TransferReason.BROKER);
    for (long id : List.of(parents, wallet, condo, salary, shop)) {
      spending(r, id);
    }
    // a day apart; the shop paid 30.03 on the same account the money arrived to: not a candidate, it stays spending
    is(r, houseOut, TransferKind.OWN, TransferReason.PAIR);
    is(r, houseIn, TransferKind.OWN, TransferReason.PAIR);
  }

  @Test
  void aPairNeedsOneCandidateEachSideAndAFewDays() {
    long out = add(REV, "2026-03-01", "To Luca Bianchi", "-50");
    add(BANK, "2026-03-02", "Bonifico a Vostro favore disposto da: MITT.: Anna Verdi", "50");
    add(BANK, "2026-03-03", "Bonifico a Vostro favore disposto da: MITT.: Paolo Neri", "50");
    long late = add(REV, "2026-04-01", "Top-Up by *1234", "250");
    add(BANK, "2026-03-25", "PAGAMENTO POS PRESSO Revolut**1234* Dublin", "-250");
    long topUp = add(REV, "2026-05-02", "Top-Up by *1234", "120");
    long card = add(BANK, "2026-04-30", "PAGAMENTO POS PRESSO Revolut**1234* Dublin", "-120");
    TransferDetector.Result r = detect();
    spending(r, out);
    spending(r, late);
    is(r, topUp, TransferKind.OWN, TransferReason.PAIR);
    is(r, card, TransferKind.OWN, TransferReason.PAIR);
    assertEquals(List.of(), r.ownNames(), "no name on a card top-up");
  }

  @Test
  void theOtherSideOfASavingsTransferBetweenTwoAccountsOfTheApp() {
    long out = add("Checking", "2026-09-28", "Transfer to savings", "-300");
    long in = add("Savings", "2026-09-28", "Transfer from checking", "300");
    long degiro = add("Checking", "2026-09-29", "Mario Esempio To Stichting Degiro", "-500");
    long refund = add("Savings", "2026-09-29", "Rimborso spese", "500");
    TransferDetector.Result r = detect();
    is(r, out, TransferKind.OWN, TransferReason.SAVINGS);
    assertEquals(in, r.decisions().get(out).pair());
    is(r, in, TransferKind.OWN, TransferReason.PAIR);
    is(r, degiro, TransferKind.INVESTMENT, TransferReason.BROKER);
    spending(r, refund);
  }

  @Test
  void theUserDecidesOnTop() {
    long wallet = add(REV, "2026-09-02", "Satispay app top-up Satispay Europe S.A.", "-50");
    long savings = add(REV, "2026-09-01", "To Instant Access Savings", "-500");
    long friend = add(REV, "2026-09-03", "Cena To Mario Esempio", "-20");
    long derived = add(REV, "2026-09-04", "Into the holiday box", "-80");
    rows.set((int) derived - 1, new TransferDetector.Row(derived, REV, LocalDateTime.parse("2026-09-04T10:00:00"),
        "Into the holiday box", new BigDecimal("-80"), "EUR", false, null, true));
    long byHand = add(REV, "2026-09-05", "To Instant Access Savings", "-70");
    rows.set((int) byHand - 1, new TransferDetector.Row(byHand, REV, LocalDateTime.parse("2026-09-05T10:00:00"),
        "To Instant Access Savings", new BigDecimal("-70"), "EUR", true, null, false));

    TransferDetector.Result r = detect(
        new TransferDetector.Rule("satispay", TransferDetector.Match.TEXT, TransferKind.OWN),
        new TransferDetector.Rule("instant access savings", TransferDetector.Match.NAME, null),
        new TransferDetector.Rule("Mario Esempio", TransferDetector.Match.NAME, TransferKind.OWN));
    is(r, wallet, TransferKind.OWN, TransferReason.RULE);
    is(r, savings, null, TransferReason.RULE);
    is(r, friend, TransferKind.OWN, TransferReason.RULE);
    is(r, derived, TransferKind.OWN, TransferReason.DERIVED);
    is(r, byHand, null, TransferReason.MANUAL);
    assertEquals(List.of("mario esempio"), r.ownNames());
  }

  @Test
  void aRuleCanCountFromADayOn() {
    long before = add(REV, "2026-11-20", "To pocket EUR Bills from EUR", "-450");
    long after = add(REV, "2026-12-01", "To pocket EUR Bills from EUR", "-450");
    TransferDetector.Result r = detect(new TransferDetector.Rule("to pocket eur bills", TransferDetector.Match.TEXT, null,
        java.time.LocalDate.of(2026, 11, 27)));
    // before the day the rule does not count: a pocket, so a transfer; from the day on, not a transfer (spending)
    is(r, before, TransferKind.OWN, TransferReason.SAVINGS);
    is(r, after, null, TransferReason.RULE);
  }
}
