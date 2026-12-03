package com.rondinella.moneymanageapi.transfers;

import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferKind;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferReason;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which movements are transfers: money moved between the user's own accounts (another bank account, a savings pocket,
 * himself) or sent to (or back from) a broker. Transfers are neither spending nor income. Pure: the movements and the
 * rules in, a decision per movement out; nothing read or written here.
 * <p>
 * For each movement, the first that applies:
 * <ol>
 *   <li>chosen by hand: as the user said (also "not a transfer");</li>
 *   <li>a rule of the user, the most precise (longest) first: on the text, or on the counterparty ("own account",
 *   "investment" or "not a transfer");</li>
 *   <li>counted by a derived savings account (its transfers);</li>
 *   <li>a broker as counterparty (Degiro and the like): investment;</li>
 *   <li>a savings pocket or vault as counterparty ("Instant Access Savings", "EUR MB:...", a pocket back to "EUR"):
 *   own account;</li>
 *   <li>the same amount out of one account and into another, within {@link #PAIR_DAYS} days, when neither has
 *   another candidate: own account;</li>
 *   <li>the user himself as counterparty: a name that is the counterparty of at least {@link #NAME_PAIRS} sides of
 *   such pairs.</li>
 * </ol>
 */
public final class TransferDetector {

  public static final int PAIR_DAYS = 4;
  public static final BigDecimal PAIR_MIN = new BigDecimal("5");
  public static final int NAME_PAIRS = 2;

  /** Where a rule looks: the whole text, or the counterparty (the name after "To", "From", "a favore di:"...). */
  public enum Match {
    TEXT,
    NAME
  }

  /** A movement as the detector sees it; {@code manual}: chosen by hand, {@code manualKind} its kind (null: none). */
  public record Row(long id, String account, LocalDateTime datetime, String description, BigDecimal amount,
                    String currency, boolean manual, TransferKind manualKind, boolean derivedMatch) {
  }

  /** A rule of the user; {@code kind} null: "not a transfer"; {@code validFrom}: only for movements from that day */
  public record Rule(String pattern, Match match, TransferKind kind, java.time.LocalDate validFrom) {

    public Rule(String pattern, Match match, TransferKind kind) {
      this(pattern, match, kind, null);
    }
  }

  /**
   * {@code kind} null: not a transfer ({@code reason} RULE or MANUAL when the user said so, null when nothing found
   * one); {@code pair}: the movement on the other account, when one was found.
   */
  public record Decision(TransferKind kind, TransferReason reason, Long pair) {
  }

  /** the decisions, and the names recognised as the user's (from the pairs, and his rules) */
  public record Result(Map<Long, Decision> decisions, List<String> ownNames) {
  }

  private static final Decision NONE = new Decision(null, null, null);

  private static final Pattern BROKERS = Pattern.compile("\\b(degiro|flatexdegiro|flatex|scalable capital|trade republic|"
      + "traderepublic|directa sim|interactive brokers|ibkr|xtb|etoro|moneyfarm|freedom24|trading ?212|saxo bank|"
      + "lightyear|bitpanda|justetf|fineco ?bank)\\b");
  // a pocket or vault, a money box ("EUR MB:<id>"), or a bare currency: money back from a named pocket ("Car To EUR")
  /** interest paid by a savings pocket: income, not a transfer, though its text names the pocket */
  private static final Pattern INTEREST = Pattern.compile("\\binterest (paid|earned)\\b");
  private static final Pattern POCKETS = Pattern.compile("\\b(savings|pocket|vault|salvadanaio)\\b|^[a-z]{3} mb:|^[a-z]{3}$");

  private TransferDetector() {
  }

  public static Result detect(List<Row> rows, List<Rule> rules) {
    List<Rule> ordered = rules.stream()
        .sorted(Comparator.comparing((Rule r) -> -normalize(r.pattern()).length())).toList();
    Map<Long, Decision> out = new LinkedHashMap<>();
    Map<Long, String> counterparties = new HashMap<>();
    Set<Long> settled = new java.util.HashSet<>(); // by hand or by a rule: the pairs do not change them
    for (Row r : rows) {
      String cp = counterparty(r.description());
      counterparties.put(r.id(), cp);
      if (r.manual()) {
        out.put(r.id(), new Decision(r.manualKind(), TransferReason.MANUAL, null));
        settled.add(r.id());
        continue;
      }
      Rule rule = firstRule(ordered, r.description(), cp, r.datetime());
      if (rule != null) {
        out.put(r.id(), new Decision(rule.kind(), TransferReason.RULE, null)); // kind null: "not a transfer"
        settled.add(r.id());
      } else if (r.derivedMatch()) {
        out.put(r.id(), new Decision(TransferKind.OWN, TransferReason.DERIVED, null));
      } else if (BROKERS.matcher(cp != null ? cp : normalize(r.description())).find()) {
        out.put(r.id(), new Decision(TransferKind.INVESTMENT, TransferReason.BROKER, null));
      } else if (cp != null && POCKETS.matcher(cp).find() && !INTEREST.matcher(normalize(r.description())).find()) {
        out.put(r.id(), new Decision(TransferKind.OWN, TransferReason.SAVINGS, null));
      } else {
        out.put(r.id(), NONE);
      }
    }

    // same amount out of one account and into another, a few days apart, each the only candidate of the other: among
    // the movements nothing decided yet and the ones already found as own-account transfers (the other side of a
    // savings transfer between two accounts of the app); never an investment, never two already decided
    Map<Long, List<Row>> candidates = new HashMap<>();
    List<Row> open = rows.stream().filter(r -> !settled.contains(r.id()) && out.get(r.id()).kind() != TransferKind.INVESTMENT
        && r.amount() != null && r.datetime() != null && r.account() != null
        && r.amount().abs().compareTo(PAIR_MIN) >= 0).toList();
    Map<String, List<Row>> byAmount = new HashMap<>();
    for (Row r : open) {
      byAmount.computeIfAbsent(r.amount().abs().stripTrailingZeros().toPlainString() + "|" + currency(r), k -> new ArrayList<>())
          .add(r);
    }
    for (List<Row> same : byAmount.values()) {
      for (Row a : same) {
        for (Row b : same) {
          if (a.amount().signum() < 0 && b.amount().signum() > 0 && !a.account().equals(b.account())
              && Math.abs(Duration.between(a.datetime(), b.datetime()).toHours()) <= PAIR_DAYS * 24L
              && (out.get(a.id()).kind() == null || out.get(b.id()).kind() == null)) {
            candidates.computeIfAbsent(a.id(), k -> new ArrayList<>()).add(b);
            candidates.computeIfAbsent(b.id(), k -> new ArrayList<>()).add(a);
          }
        }
      }
    }
    Map<String, Integer> pairNames = new HashMap<>();
    for (Row a : open) {
      List<Row> mine = candidates.get(a.id());
      if (a.amount().signum() >= 0 || mine == null || mine.size() != 1) {
        continue;
      }
      Row b = mine.getFirst();
      if (candidates.get(b.id()).size() != 1) {
        continue;
      }
      for (Row side : List.of(a, b)) {
        Decision now = out.get(side.id());
        long other = (side == a ? b : a).id();
        // a side already found keeps its reason; it only gets the movement it pairs with
        out.put(side.id(), now.kind() == null ? new Decision(TransferKind.OWN, TransferReason.PAIR, other)
            : new Decision(now.kind(), now.reason(), other));
        String name = nameOf(counterparties.get(side.id()));
        if (name != null && now.kind() == null) {
          pairNames.merge(name, 1, Integer::sum);
        }
      }
    }

    // the user himself: the counterparty of at least NAME_PAIRS sides of those pairs (money that left one of his
    // accounts "to X" and reached another "from X": X is him); then the names of his rules
    Set<String> names = new LinkedHashSet<>();
    pairNames.entrySet().stream().filter(e -> e.getValue() >= NAME_PAIRS).map(Map.Entry::getKey).sorted()
        .forEach(names::add);
    for (Row r : rows) {
      Decision now = out.get(r.id());
      String cp = counterparties.get(r.id());
      if (now.kind() != null || settled.contains(r.id()) || cp == null) {
        continue;
      }
      for (String name : names) {
        if (isName(cp, name)) {
          out.put(r.id(), new Decision(TransferKind.OWN, TransferReason.OWN_NAME, null));
          break;
        }
      }
    }
    for (Rule rule : rules) {
      if (rule.match() == Match.NAME && rule.kind() == TransferKind.OWN) {
        names.add(normalize(rule.pattern()));
      }
    }
    return new Result(out, List.copyOf(names));
  }

  private static Rule firstRule(List<Rule> ordered, String description, String counterparty, LocalDateTime at) {
    String text = normalize(description);
    for (Rule rule : ordered) {
      String p = normalize(rule.pattern());
      if (p.isEmpty() || (rule.validFrom() != null && (at == null || at.toLocalDate().isBefore(rule.validFrom())))) {
        continue;
      }
      if (rule.match() == Match.TEXT ? text.contains(p) : counterparty != null && isName(counterparty, p)) {
        return rule;
      }
    }
    return null;
  }

  /** the counterparty starts with the name, or with its words the other way round ("rondinella raoul") */
  static boolean isName(String counterparty, String name) {
    if (startsWithWords(counterparty, name)) {
      return true;
    }
    String[] words = name.split(" ");
    if (words.length == 2) {
      return startsWithWords(counterparty, words[1] + " " + words[0]);
    }
    return false;
  }

  private static boolean startsWithWords(String text, String start) {
    return text.startsWith(start) && (text.length() == start.length() || !Character.isLetterOrDigit(text.charAt(start.length())));
  }

  /**
   * The other side of a movement, lower case, from the way the banks write it: "... a favore di: X" and "MITT.: X"
   * (Italian transfers), "Payment from X", and the last "To X" / "From X" (Revolut). Null when the text has none (a
   * card payment).
   */
  static String counterparty(String description) {
    String d = normalize(description);
    if (d.isEmpty()) {
      return null;
    }
    for (String marker : List.of("a favore di:", "mitt.:", "disposto da:", "payment from ")) {
      int i = d.lastIndexOf(marker);
      if (i >= 0) {
        return clean(d.substring(i + marker.length()));
      }
    }
    // the last " to " or " from " (-1: the text starts with it, -2: none)
    int to = d.lastIndexOf(" to ");
    if (to < 0) {
      to = d.startsWith("to ") ? -1 : -2;
    }
    int from = d.lastIndexOf(" from ");
    if (from < 0) {
      from = d.startsWith("from ") ? -1 : -2;
    }
    if (to == -2 && from == -2) {
      return null;
    }
    return clean(to > from ? d.substring(to + 4) : d.substring(from + 6));
  }

  private static String clean(String text) {
    String t = text.strip();
    int benef = t.indexOf(" benef");
    if (benef >= 0) {
      t = t.substring(0, benef).strip();
    }
    return t.isEmpty() ? null : t;
  }

  /** a person's name from a counterparty: its first words made of letters (2 to 4), null if fewer than two */
  static String nameOf(String counterparty) {
    if (counterparty == null) {
      return null;
    }
    List<String> words = new ArrayList<>();
    for (String w : counterparty.split(" ")) {
      if (!w.matches("[\\p{L}'’-]+") || words.size() == 4) {
        break;
      }
      words.add(w);
    }
    return words.size() >= 2 ? String.join(" ", words) : null;
  }

  private static String currency(Row r) {
    return r.currency() == null ? "EUR" : r.currency().toUpperCase(Locale.ROOT);
  }

  /** lower case, spaces in a row as one */
  static String normalize(String text) {
    return text == null ? "" : text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
