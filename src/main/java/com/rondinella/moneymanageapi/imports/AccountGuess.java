package com.rondinella.moneymanageapi.imports;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/**
 * The account a file goes into, as {@code /detect} proposes it.
 * <ul>
 *   <li>{@code name}: the best account there, preselected (null: none fits);</li>
 *   <li>{@code suggestedNew}: the name of a new account to propose when none fits;</li>
 *   <li>{@code candidates}: the accounts there that could be it, best first;</li>
 *   <li>{@code fixed}: the importer decides the account itself ({@code name}), the user does not choose.</li>
 * </ul>
 */
public record AccountGuess(String name, String suggestedNew, List<String> candidates, boolean fixed) {

  /** the account the importer itself writes into; a candidate when it is already there */
  public static AccountGuess fixed(String name, List<String> accounts) {
    List<String> there = accounts.stream().filter(a -> a.equalsIgnoreCase(name)).toList();
    return new AccountGuess(there.isEmpty() ? name : there.getFirst(), null, there, true);
  }

  /** the accounts whose name contains {@code word} (any case) and none of {@code excluded}, best first */
  public static AccountGuess containing(List<String> accounts, String word, List<String> excluded,
                                        String suggestedNew) {
    return ranked(accounts, a -> {
      String l = lower(a);
      return l.contains(lower(word)) && excluded.stream().noneMatch(x -> l.contains(lower(x))) ? 1 : -1;
    }, suggestedNew);
  }

  /**
   * The accounts with a score above 0, highest first; on the same score the name closest to the bare word (the
   * shortest), then by name. None: {@code suggestedNew}.
   */
  public static AccountGuess ranked(List<String> accounts, ToIntFunction<String> score, String suggestedNew) {
    List<String> candidates = new ArrayList<>(accounts.stream().filter(a -> score.applyAsInt(a) > 0).toList());
    candidates.sort(Comparator.comparingInt((String a) -> -score.applyAsInt(a)).thenComparingInt(String::length)
        .thenComparing(String.CASE_INSENSITIVE_ORDER));
    if (candidates.isEmpty()) {
      return new AccountGuess(null, suggestedNew, List.of(), false);
    }
    return new AccountGuess(candidates.getFirst(), null, List.copyOf(candidates), false);
  }

  static String lower(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT);
  }
}
