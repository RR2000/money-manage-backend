package com.rondinella.moneymanageapi.imports;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/**
 * The account a file goes into, as {@code /detect} proposes it.
 * <ul>
 *   <li>{@code name}: the best account there, preselected (null: none fits);</li>
 *   <li>{@code id}: the id of the page of {@code name} ({@link AccountPages#idOf}), null when {@code name} is;</li>
 *   <li>{@code suggestedNew}: the name of a new account to propose when none fits;</li>
 *   <li>{@code candidates}: the accounts there that could be it, best first, and {@code candidateIds} their page ids,
 *   in the same order;</li>
 *   <li>{@code fixed}: the importer decides the account itself ({@code name}), the user does not choose;</li>
 *   <li>{@code named}: the file names {@code name} itself (e.g. the only section of a statement is "Bills" and
 *   there is one account called after it): sure even with other candidates.</li>
 * </ul>
 */
public record AccountGuess(String name, String id, String suggestedNew, List<String> candidates,
                           List<String> candidateIds, boolean fixed, boolean named) {

  private static AccountGuess of(String name, String suggestedNew, List<String> candidates, boolean fixed) {
    return new AccountGuess(name, name == null ? null : AccountPages.idOf(name), suggestedNew, List.copyOf(candidates),
        candidates.stream().map(AccountPages::idOf).toList(), fixed, false);
  }

  /** the same, with {@code name} named by the file itself */
  public AccountGuess asNamed() {
    return new AccountGuess(name, id, suggestedNew, candidates, candidateIds, fixed, name != null);
  }

  /** the account the importer itself writes into; a candidate when it is already there */
  public static AccountGuess fixed(String name, List<String> accounts) {
    List<String> there = accounts.stream().filter(a -> a.equalsIgnoreCase(name)).toList();
    return of(there.isEmpty() ? name : there.getFirst(), null, there, true);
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
      return of(null, suggestedNew, List.of(), false);
    }
    return of(candidates.getFirst(), null, candidates, false);
  }

  static String lower(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT);
  }
}
