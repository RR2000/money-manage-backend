package com.rondinella.moneymanageapi.banktransactions.intesa;

import com.rondinella.moneymanageapi.banktransactions.RevolutMerge;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaImport.QuarterView;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaImport.Read;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaImport.SectionView;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.Sec;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.Style;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Part;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Section;
import com.rondinella.moneymanageapi.banktransactions.intesa.IntesaStatement.Statement;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.mov;
import static com.rondinella.moneymanageapi.banktransactions.intesa.IntesaPdfs.shapeless;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Intesa statements read from made-up PDFs in the three ways the bank prints them, and checked quarter by quarter. */
class IntesaStatementTests {

  private static final LocalDate SEP_30 = LocalDate.of(2025, 9, 30);
  private static final LocalDate DEC_31 = LocalDate.of(2025, 12, 31);

  private static Sec account() {
    return Sec.of("1234.56",
        mov("2025-10-02", "-12.50", "Pagamento POS", "PRESSO NEGOZIO ESEMPIO"),
        mov("2025-10-15", "2000.00", "Bonifico a Vostro favore disposto da:", "MITT.: DATORE ESEMPIO SRL"),
        mov("2025-11-03", "-1050.25", "Bonifico da Voi disposto a favore di:", "BENEF.: AFFITTO ESEMPIO",
            "INFO: canone"),
        mov("2025-12-30", "-3.00", "Commissione"));
  }

  private static Sec salvadanaio() {
    return Sec.of("100.00", mov("2025-11-10", "50.00", "Versamento su XME Salvadanaio"));
  }

  private static Statement read(byte[] pdf) throws IOException {
    return IntesaStatement.parse(IntesaPdf.read(pdf));
  }

  private static BigDecimal d(String v) {
    return new BigDecimal(v);
  }

  @Test
  void aTextStatementHasBothSectionsWithTheirBalancesAndTotals() throws IOException {
    Statement s = read(IntesaPdfs.statement(Style.TEXT, SEP_30, account(), salvadanaio()));
    assertEquals(IntesaPdf.Kind.TEXT, s.kind());
    assertEquals("2025Q4", s.quarter());
    assertEquals(SEP_30, s.from());
    assertEquals(DEC_31, s.to());

    Section a = s.account();
    assertEquals(4, a.movements().size());
    assertEquals(0, d("1234.56").compareTo(a.opening()));
    assertEquals(0, d("1065.75").compareTo(a.bankDebits()));
    assertEquals(0, d("2000.00").compareTo(a.bankCredits()));
    assertEquals(0, d("2168.81").compareTo(a.closing()));
    assertEquals(DEC_31, a.closingDay());
    assertEquals(0, d("-1050.25").compareTo(a.movements().get(2).amount()));
    assertEquals(LocalDate.of(2025, 11, 3), a.movements().get(2).day());
    // the first line and the details (MITT., BENEF., the line right after the first)
    assertEquals("Bonifico da Voi disposto a favore di: BENEF.: AFFITTO ESEMPIO",
        a.movements().get(2).description());
    assertEquals("Pagamento POS PRESSO NEGOZIO ESEMPIO", a.movements().get(0).description());
    assertTrue(a.doubts().isEmpty());

    Section v = s.sections().get(Part.SALVADANAIO);
    assertEquals(1, v.movements().size());
    assertEquals(0, d("150.00").compareTo(v.closing()));

    QuarterView q = IntesaImport.check(List.of(new Read("q4.pdf", s))).getFirst();
    assertTrue(q.ok(), q.problems().toString());
    SectionView sv = q.sections().getFirst();
    assertTrue(sv.totalsOk());
    assertTrue(sv.balanceOk());
    assertNull(sv.chainOk());
  }

  @Test
  void aQuarterThatDoesNotReconcileIsReportedAndNotImported() throws IOException {
    // the bank's debits say 1,065.76: one cent the movements do not have
    Sec wrong = new Sec(d("1234.56"), account().movements(), d("1065.76"), null, null);
    Statement q3 = read(IntesaPdfs.statement(Style.TEXT, LocalDate.of(2025, 6, 30),
        Sec.of("1000.00", mov("2025-07-01", "234.56", "Accredito esempio")), Sec.of("100.00")));
    Statement q4 = read(IntesaPdfs.statement(Style.TEXT, SEP_30, wrong, salvadanaio()));
    // the next quarter opens at a balance that is not the closing of this one
    Statement q1 = read(IntesaPdfs.statement(Style.TEXT, DEC_31, Sec.of("2000.00"), Sec.of("150.00")));

    List<Read> read = List.of(new Read("q1", q1), new Read("q4", q4), new Read("q3", q3));
    List<QuarterView> quarters = IntesaImport.check(read);
    assertEquals(List.of("2025Q3", "2025Q4", "2026Q1"), quarters.stream().map(QuarterView::quarter).toList());
    assertTrue(quarters.get(0).ok());
    assertFalse(quarters.get(1).ok());
    assertTrue(quarters.get(1).problems().contains("TOTALS"));
    assertTrue(quarters.get(1).sections().getFirst().chainOk());
    assertFalse(quarters.get(2).ok());
    assertEquals(List.of("CHAIN"), quarters.get(2).problems());

    // only the quarter that reconciles becomes rows, with the balance after each
    Map<Part, List<RevolutMerge.Row>> rows = IntesaImport.rows(read, quarters);
    assertEquals(1, rows.get(Part.ACCOUNT).size());
    assertEquals(0, d("1234.56").compareTo(rows.get(Part.ACCOUNT).getFirst().balance()));
    assertEquals("Current", rows.get(Part.ACCOUNT).getFirst().product());
    assertTrue(rows.get(Part.SALVADANAIO).isEmpty());
  }

  @Test
  void theSameQuarterTwiceIsADuplicate() throws IOException {
    Statement q4 = read(IntesaPdfs.statement(Style.TEXT, SEP_30, account(), salvadanaio()));
    List<QuarterView> quarters = IntesaImport.check(List.of(new Read("a", q4), new Read("b", q4),
        new Read("c", null)));
    assertEquals(List.of("UNREADABLE"), quarters.get(0).problems());
    assertTrue(quarters.get(1).ok());
    assertEquals(List.of("DUPLICATE"), quarters.get(2).problems());
  }

  @Test
  void amountsDrawnAsImagesAreReadWithTheShapesOfTheAmountFont() throws IOException {
    Statement s = read(IntesaPdfs.statement(Style.IMAGES, SEP_30, account(), salvadanaio()));
    assertEquals(IntesaPdf.Kind.IMAGE_AMOUNTS, s.kind());
    Section a = s.account();
    assertEquals(4, a.movements().size());
    assertEquals(0, d("-1050.25").compareTo(a.movements().get(2).amount()));
    assertEquals(0, d("2000.00").compareTo(a.movements().get(1).amount()));
    assertEquals(0, d("1065.75").compareTo(a.bankDebits()));
    // the balance at the end of the year, in its box, is the closing of the last quarter
    assertEquals(0, d("2168.81").compareTo(a.closing()));
    // no titles as text: the second opening is the Salvadanaio; its closing is not printed, it is worked out
    Section v = s.sections().get(Part.SALVADANAIO);
    assertEquals(1, v.movements().size());
    assertNull(v.closing());
    assertEquals(0, d("150.00").compareTo(v.closingOrComputed()));

    QuarterView q = IntesaImport.check(List.of(new Read("q4", s))).getFirst();
    assertTrue(q.ok(), q.problems().toString());
    assertFalse(q.sections().get(1).closingPrinted());
    assertNull(q.sections().get(1).balanceOk());
  }

  @Test
  void aShapeTheAmountFontDoesNotHaveIsDoubtfulNeverGuessed() throws IOException {
    Sec sec = Sec.of("1234.56", mov("2025-10-02", "-12.50", "Pagamento POS"),
        shapeless("2025-10-03", "-7.00", "Pagamento POS"));
    Statement s = read(IntesaPdfs.statement(Style.IMAGES, SEP_30, sec, Sec.of("0.00")));
    Section a = s.account();
    assertEquals(1, a.movements().size());
    assertEquals(1, a.doubts().size());
    assertEquals("AMOUNT_NOT_READABLE", a.doubts().getFirst().reason());
    assertEquals(LocalDate.of(2025, 10, 3), a.doubts().getFirst().day());

    QuarterView q = IntesaImport.check(List.of(new Read("q4", s))).getFirst();
    assertFalse(q.ok());
    assertTrue(q.problems().contains("DOUBTFUL"));
    assertTrue(IntesaImport.rows(List.of(new Read("q4", s)), List.of(q)).get(Part.ACCOUNT).isEmpty());
  }

  @Test
  void aFontOfPrivateCodesIsDecodedDigitsByShiftLettersFromTheLayout() throws IOException {
    Statement s = read(IntesaPdfs.statement(Style.PRIVATE, SEP_30, account(), salvadanaio()));
    assertEquals(IntesaPdf.Kind.PRIVATE_FONT, s.kind());
    Section a = s.account();
    assertEquals(4, a.movements().size());
    assertEquals(0, d("1234.56").compareTo(a.opening()));
    assertEquals(0, d("2168.81").compareTo(a.closing()));
    // the euro sign after the totals is a code no phrase teaches: the amounts are read all the same
    assertEquals(0, d("1065.75").compareTo(a.bankDebits()));
    assertEquals(0, d("2000.00").compareTo(a.bankCredits()));
    assertEquals("Commissione", a.movements().get(3).description());
    assertEquals(1, s.sections().get(Part.SALVADANAIO).movements().size());
    assertTrue(IntesaImport.check(List.of(new Read("q4", s))).getFirst().ok());
  }

  @Test
  void theLettersAreLearnedFromThePhrasesOfTheLayout() {
    // a made-up substitution: each letter on a code of its own, digits by the shift, the space on U+E094
    Map<Character, Integer> codes = new HashMap<>();
    String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    for (int i = 0; i < alphabet.length(); i++) {
      codes.put(alphabet.charAt(i), 0xE300 + (i * 7) % alphabet.length());
    }
    java.util.function.Function<String, String> encode = text -> {
      StringBuilder b = new StringBuilder();
      for (char ch : text.toCharArray()) {
        b.appendCodePoint(ch == ' ' ? 0xE094 : ch == '.' ? 0xE03E : Character.isDigit(ch) ? 0xE0BE + ch - '0'
            : codes.getOrDefault(ch, (int) ch));
      }
      return b.toString();
    };
    List<String> pieces = List.of(encode.apply("Dettaglio movimenti del conto corrente."),
        encode.apply("Saldo iniziale al 30.09.2025"), encode.apply("Totali"), encode.apply("Saldo finale al 31.12.2025"),
        encode.apply("Zuppa"));
    Map<Integer, Character> letters = IntesaCodes.learn(pieces);
    assertEquals("Saldo iniziale al 30.09.2025", IntesaCodes.decode(pieces.get(1), letters));
    assertEquals("Dettaglio movimenti del conto corrente.", IntesaCodes.decode(pieces.get(0), letters));
    // letters no phrase has stay unknown, a label still matches with them
    assertEquals("????a", IntesaCodes.decode(pieces.get(4), letters));
    assertTrue(IntesaStatement.starts("Sa?do iniziale al", "Saldo iniziale al"));
    assertFalse(IntesaStatement.starts("Saldo finale al", "Saldo iniziale al"));
    // no private codes: nothing to learn
    assertTrue(IntesaCodes.learn(List.of("Saldo iniziale al 30.09.2025")).isEmpty());
  }

  @Test
  void amountsWithTheirSeparators() {
    assertEquals(0, d("15019.30").compareTo(IntesaStatement.amount("15.019,30")));
    assertEquals(0, d("1345.93").compareTo(IntesaStatement.amount("+1.345,93€")));
    assertEquals(0, d("1234.56").compareTo(IntesaStatement.amount("1\u0019234,56")));
    assertEquals(0, d("-0.50").compareTo(IntesaStatement.amount("-0,50")));
    assertNull(IntesaStatement.amount("1?.234,56"));
    assertNull(IntesaStatement.amount("12.50"));
  }
}
