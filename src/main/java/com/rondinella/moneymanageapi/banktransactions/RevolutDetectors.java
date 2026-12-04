package com.rondinella.moneymanageapi.banktransactions;

import com.rondinella.moneymanageapi.imports.AccountGuess;
import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Revolut account statements told by {@link RevolutMerge}'s own reading: a file it reads rows from is a Revolut
 * statement (the plain export with its {@code Started Date} header and the columns it needs, or a statement with
 * sections); when every row is of the savings product ({@link RevolutMerge#SAVINGS_HEADER}) it is a savings statement.
 */
public final class RevolutDetectors {

  private static final List<String> SAVINGS_WORDS = List.of("saving", "risparm", "deposit");

  private RevolutDetectors() {
  }

  /** the rows of the file, read once for both detectors; empty when it is not a Revolut statement */
  static List<RevolutMerge.Row> rows(FileSample file) {
    List<RevolutMerge.Row> rows = file.shared("revolut.rows", () -> {
      if (file.text().isBlank()) {
        return List.of();
      }
      try {
        return RevolutMerge.parse(file.text());
      } catch (Exception e) {
        return List.of();
      }
    });
    return rows == null ? List.of() : rows;
  }

  static Set<String> products(List<RevolutMerge.Row> rows) {
    return rows.stream().map(RevolutMerge.Row::product).collect(Collectors.toCollection(TreeSet::new));
  }

  static boolean savingsOnly(List<RevolutMerge.Row> rows) {
    return !rows.isEmpty() && rows.stream().allMatch(r -> RevolutMerge.SAVINGS_PRODUCT.equalsIgnoreCase(r.product()));
  }

  static boolean savingsName(String account) {
    String l = account.toLowerCase(Locale.ROOT);
    return SAVINGS_WORDS.stream().anyMatch(l::contains);
  }

  /** the words of a product that can be in an account's name ("Personal Account (EUR)": personal) */
  static Set<String> words(String product) {
    Set<String> out = new TreeSet<>();
    for (String w : product.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
      if (w.length() >= 3 && !Set.of("account", "eur", "accounts").contains(w)) {
        out.add(w);
      }
    }
    return out;
  }

  /** the account statement (current account, pockets) */
  @Component
  public static class Account implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.REVOLUT;
    }

    @Override
    public int detect(FileSample file) {
      List<RevolutMerge.Row> rows = rows(file);
      return rows.isEmpty() || savingsOnly(rows) ? NONE : SURE;
    }

    /**
     * the accounts with "revolut" in the name (not a savings one); first the one named after the product the merge
     * takes by default ({@link RevolutMergeImport#defaultProduct})
     */
    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      Set<String> products = products(rows(file));
      Set<String> product = words(RevolutMergeImport.defaultProduct(products));
      java.util.function.ToIntFunction<String> score = a -> {
        String l = a.toLowerCase(Locale.ROOT);
        if (!l.contains("revolut") || savingsName(a)) {
          return 0;
        }
        return 1 + (int) product.stream().filter(l::contains).count();
      };
      AccountGuess guess = AccountGuess.ranked(accounts, score, "Revolut");
      // a statement of one section only ("Bills (EUR)") and one account named after it ("Revolut Bills"): that one
      boolean named = products.size() == 1 && !product.isEmpty()
          && accounts.stream().filter(a -> score.applyAsInt(a) > 1).count() == 1;
      return named ? guess.asNamed() : guess;
    }
  }

  /** the statement of a savings account */
  @Component
  public static class Savings implements ImportDetector {

    @Override
    public ImportKind kind() {
      return ImportKind.REVOLUT_SAVINGS;
    }

    @Override
    public int detect(FileSample file) {
      return savingsOnly(rows(file)) ? SURE : NONE;
    }

    /** the savings accounts, the Revolut ones first */
    @Override
    public AccountGuess account(FileSample file, List<String> accounts) {
      return AccountGuess.ranked(accounts, a -> !savingsName(a) ? 0
          : a.toLowerCase(Locale.ROOT).contains("revolut") ? 2 : 1, "Revolut Savings");
    }
  }
}
