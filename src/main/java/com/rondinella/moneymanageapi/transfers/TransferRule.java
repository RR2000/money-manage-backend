package com.rondinella.moneymanageapi.transfers;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * A rule of the user on top of the transfer detection: a text of the description ({@link TransferDetector.Match#TEXT})
 * or a counterparty ({@link TransferDetector.Match#NAME}) that is his own account, an investment, or not a transfer.
 */
@Getter
@Setter
@Entity
public class TransferRule {

  public enum Kind {
    OWN,
    INVESTMENT,
    /** not a transfer, whatever the detection says */
    NONE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String pattern;
  @Enumerated(EnumType.STRING)
  @Column(name = "match_on")
  TransferDetector.Match match;
  @Enumerated(EnumType.STRING)
  Kind kind;
  /** the rule counts for movements from this day on; null: always */
  java.time.LocalDate validFrom;
  Instant createdAt;
}
