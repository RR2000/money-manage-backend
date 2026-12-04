package com.rondinella.moneymanageapi.banktransactions.intesa;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The text of an Intesa statement whose font maps its characters to private-use codes (2025Q2). The digits are a shift
 * (U+E0BE..U+E0C7 are 0-9) and a few codes of punctuation are fixed; the letters are learned from phrases every
 * statement has (each phrase aligned with a piece of text of the same shape, the codes already known fixing the rest).
 * A code not known decodes as {@code ?}, which the labels treat as any letter.
 */
public final class IntesaCodes {

  public static final char UNKNOWN = '?';
  private static final int DIGIT0 = 0xE0BE;
  private static final Map<Integer, Character> FIXED = Map.of(0xE03E, '.', 0xE095, '.', 0xE096, ',', 0xE041, '+',
      0xE094, ' ', 0xE035, ' ', 0xE065, ':');
  /** phrases of the bank's own layout, in the order they are tried (the longer ones first fix most letters) */
  static final List<String> KNOWN = List.of("Saldo iniziale al", "Data Operazione", "Data Valuta", "Descrizione",
      "Addebiti", "Accrediti", "Totali", "Saldo finale al", "Dettaglio movimenti del conto corrente.",
      "Dettaglio movimenti del XME Salvadanaio.", "Bonifico a Vostro favore disposto da:",
      "Bonifico da Voi disposto a favore di:", "Pagamento POS", "Premio polizza",
      "Versamento contanti su sportello automatico", "Pagamento ADUE", "Commissione", "Prelievo", "PRESSO",
      "BIC. ORD.:", "COD. DISP.:", "Totale accrediti", "Totale addebiti", "Saldo del periodo");

  private IntesaCodes() {
  }

  public static boolean isPrivate(int c) {
    return c >= 0xE000 && c <= 0xF8FF;
  }

  /** a space of the layout: blanks, figure and no-break spaces, the private codes of a space */
  public static boolean isSpace(int c) {
    return Character.isWhitespace(c) || c == ' ' || c == ' ' || c == ' '
        || (isPrivate(c) && FIXED.get(c) != null && FIXED.get(c) == ' ');
  }

  /** the character of a code with the letters known, or {@link #UNKNOWN}; other characters as they are */
  public static String decode(String raw, Map<Integer, Character> letters) {
    StringBuilder out = new StringBuilder(raw.length());
    raw.codePoints().forEach(c -> out.append(decode(c, letters)));
    return out.toString();
  }

  private static char decode(int c, Map<Integer, Character> letters) {
    if (!isPrivate(c)) {
      return c > 0xFFFF ? UNKNOWN : (char) c;
    }
    if (c >= DIGIT0 && c <= DIGIT0 + 9) {
      return (char) ('0' + c - DIGIT0);
    }
    Character f = FIXED.get(c);
    if (f != null) {
      return f;
    }
    Character l = letters.get(c);
    return l == null ? UNKNOWN : l;
  }

  /**
   * A plain text of the pages (one piece per line) decoded as {@link IntesaPdf} decodes its pieces: the letters
   * learned from the lines, every line decoded. A text without private codes stays as it is.
   */
  public static String decodeText(String text) {
    List<String> lines = List.of(text.split("\\R"));
    Map<Integer, Character> letters = learn(lines);
    if (letters.isEmpty() && text.codePoints().noneMatch(IntesaCodes::isPrivate)) {
      return text;
    }
    return String.join("\n", lines.stream().map(l -> decode(l, letters)).toList());
  }

  private static boolean fixed(int c) {
    return !isPrivate(c) || (c >= DIGIT0 && c <= DIGIT0 + 9) || FIXED.containsKey(c);
  }

  /**
   * The letters: for each known phrase the first piece of text (in the order of the document) that starts with
   * something of the same shape: the codes already known must be the phrase's characters, an unknown code always
   * stands for the same letter and no letter has two codes; after the phrase, nothing, a space or a date.
   */
  public static Map<Integer, Character> learn(List<String> pieces) {
    Map<Integer, Character> letters = new HashMap<>();
    if (pieces.stream().noneMatch(p -> p.codePoints().anyMatch(IntesaCodes::isPrivate))) {
      return letters;
    }
    for (String word : KNOWN) {
      for (String piece : pieces) {
        int[] codes = piece.strip().codePoints().toArray();
        if (codes.length < word.length()) {
          continue;
        }
        Map<Integer, Character> trial = tryWord(codes, word, letters);
        if (trial == null) {
          continue;
        }
        if (codes.length > word.length()) {
          char next = decode(codes[word.length()], Map.of());
          if (!(next == ' ' || (next >= '0' && next <= '3'))) {
            continue;
          }
        }
        letters = trial;
        break;
      }
    }
    return letters;
  }

  private static Map<Integer, Character> tryWord(int[] codes, String word, Map<Integer, Character> letters) {
    Map<Integer, Character> trial = new HashMap<>(letters);
    for (int i = 0; i < word.length(); i++) {
      int g = codes[i];
      char w = word.charAt(i);
      char known = decode(g, Map.of());
      if (Character.isDigit(known)) {
        return null;
      }
      if (fixed(g)) {
        if (known != w) {
          return null;
        }
        continue;
      }
      if (w == ' ') {
        return null;
      }
      Character had = trial.get(g);
      if (had != null) {
        if (had != w) {
          return null;
        }
        continue;
      }
      if (trial.containsValue(w)) {
        return null;
      }
      trial.put(g, w);
    }
    return trial;
  }
}
