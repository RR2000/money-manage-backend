package com.rondinella.moneymanageapi.crypto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Money the wallets put into a contract and got back from it: staking, a farm, a liquidity pair, a presale, a vault.
 * A send of BNB, a quote token or a counted token to a contract, in a transaction where nothing of those comes back
 * (so not a swap), opens a position with that contract; what later comes from the same contract goes back into it.
 * Neither is money from or to outside the wallets: a position is closed by a return with no send after it, and its
 * gain (what came back less the cost of what went in) is realised then; until then it is open. Not a taxable event
 * under the user's rule, like the swaps between crypto.
 */
public final class DefiPositions {

  private DefiPositions() {
  }

  /** what a position is: open (nothing came back, or more went in after the last return) or closed */
  public enum State { OPEN, CLOSED }

  /**
   * One position: the contract and what it says of itself, the days, the cost of what went in, the value of what came
   * back (at the prices of its day), the gain when closed, the assets moved.
   */
  public record Position(String contract, String kind, String name, String symbol, LocalDate first, LocalDate last,
                         BigDecimal cost, BigDecimal returned, BigDecimal realised, State state, List<String> assetsIn,
                         List<String> assetsOut, int sends, int returns) {
  }

  /** the address tokens are minted from: what comes from it is a receipt (an LP token, a staking share), not a swap */
  static final String MINT = "0x0000000000000000000000000000000000000000";

  /**
   * The contracts the wallets put something into: a send to a contract ({@code contracts}, never one of the wallets)
   * of an asset that matters ({@code relevant}: BNB is {@code null}), in a transaction where nothing came into the same
   * wallet but a receipt minted for it (so not a swap, of any token).
   */
  static Set<String> counterparties(List<CryptoWalletTransfer> transfers, Set<String> contracts, Set<String> own,
                                    Predicate<String> relevant) {
    Map<String, List<CryptoWalletTransfer>> byTx = new LinkedHashMap<>();
    for (CryptoWalletTransfer t : transfers) {
      if (t.getRaw() != null && t.getRaw().signum() > 0) {
        byTx.computeIfAbsent(t.getWalletId() + ":" + t.getHash(), k -> new ArrayList<>()).add(t);
      }
    }
    Set<String> out = new LinkedHashSet<>();
    for (List<CryptoWalletTransfer> legs : byTx.values()) {
      if (legs.stream().anyMatch(t -> CryptoWalletTransfer.IN.equals(t.getDirection())
          && !MINT.equalsIgnoreCase(t.getCounterparty()))) {
        continue;
      }
      for (CryptoWalletTransfer t : legs) {
        if (CryptoWalletTransfer.IN.equals(t.getDirection()) || !relevant.test(t.getContract())) {
          continue;
        }
        String cp = t.getCounterparty() == null ? null : t.getCounterparty().toLowerCase(Locale.ROOT);
        if (cp != null && contracts.contains(cp) && !own.contains(cp)) {
          out.add(cp);
        }
      }
    }
    return out;
  }

  /** the movements in or out of the wallets with one of these contracts become part of its position */
  static void mark(List<CryptoMovement> movements, Set<String> positions) {
    if (positions.isEmpty()) {
      return;
    }
    for (CryptoMovement m : movements) {
      if ((m.getKind() == CryptoMovement.Kind.DEPOSIT || m.getKind() == CryptoMovement.Kind.WITHDRAWAL)
          && m.getCounterparty() != null && positions.contains(m.getCounterparty())) {
        m.setPosition(m.getCounterparty());
      }
    }
  }
}
