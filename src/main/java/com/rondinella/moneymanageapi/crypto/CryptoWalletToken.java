package com.rondinella.moneymanageapi.crypto;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * A token seen in the history of the user's wallets, with the server's verdict and the user's choice on top
 * ({@link TokenRules}). Name and symbol are the token's own: text only, never a link.
 */
@Getter
@Setter
@Entity
public class CryptoWalletToken {

  public enum Verdict {
    /** priced by the price source and liquid enough: counted */
    VALUED,
    /** priced, but too little liquidity: not counted unless the user whitelists it */
    ILLIQUID,
    /** no price: not counted unless the user whitelists it (then the DEX price) */
    UNPRICED,
    /** an unsolicited airdrop, a link in its name, a honeypot: never counted unless whitelisted */
    SPAM,
    /** not checked yet */
    PENDING
  }

  public enum Choice {
    /** counted whatever the verdict */
    WHITELIST,
    /** never counted, in the spam list */
    SPAM,
    /** never counted, not shown */
    HIDDEN
  }

  @Embeddable
  @Getter
  @Setter
  @NoArgsConstructor
  @EqualsAndHashCode
  public static class Key implements Serializable {
    String chain;
    String contract;

    public Key(String chain, String contract) {
      this.chain = chain;
      this.contract = contract;
    }
  }

  @EmbeddedId
  Key id;
  String symbol;
  String name;
  Integer decimals;
  @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
  Verdict verdict;
  String reason;
  String priceId;
  BigDecimal liquidityUsd;
  BigDecimal volumeUsd;
  BigDecimal priceUsd;
  Instant checkedAt;
  @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
  Choice choice;

  public String contract() {
    return id.contract;
  }

  /**
   * in the history (every day it was held, at the price of that day): every token but spam, whatever its market is
   * today; spam is decided once per token and never counts
   */
  public boolean inHistory() {
    if (choice != null) {
      return choice == Choice.WHITELIST;
    }
    return verdict != Verdict.SPAM;
  }

  /** in today's holdings and totals: valued today, or whitelisted */
  public boolean counted() {
    if (choice != null) {
      return choice == Choice.WHITELIST;
    }
    return verdict == Verdict.VALUED;
  }
}
