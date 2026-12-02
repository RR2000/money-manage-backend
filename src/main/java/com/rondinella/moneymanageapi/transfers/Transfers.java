package com.rondinella.moneymanageapi.transfers;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.banktransactions.AccountBalancesChanged;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferKind;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferReason;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction.TransferSource;
import com.rondinella.moneymanageapi.common.ApiError;
import com.rondinella.moneymanageapi.savings.DerivedAccount;
import com.rondinella.moneymanageapi.savings.DerivedAccountRepository;
import com.rondinella.moneymanageapi.savings.DerivedAccounts;
import jakarta.persistence.EntityManager;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Transfers between the user's own accounts and to brokers ({@link TransferDetector}): found again after every import
 * or bank sync ({@link AccountBalancesChanged}), after a change of the rules or of a movement chosen by hand, and on
 * request. A transfer keeps its movement as it is: it gets a kind, a reason, and {@code internalTransfer}, which keeps
 * it out of spending and income everywhere (fixed costs, FIRE, the plan, the monthly totals).
 */
@Service
public class Transfers {

  public static final int MAX_RULES = 200;

  public record RuleView(long id, String pattern, TransferDetector.Match match, TransferRule.Kind kind,
                         java.time.LocalDate validFrom) {
  }

  /** {@code validFrom}: optional, the rule counts for movements from that day on */
  public record RuleRequest(String pattern, TransferDetector.Match match, TransferRule.Kind kind,
                            java.time.LocalDate validFrom) {
  }

  /** how many movements are transfers, by kind and by reason; the names recognised as the user's; his rules */
  public record Overview(long own, long investment, long byHand, Map<String, Long> byReason, List<String> ownNames,
                         List<RuleView> rules) {
  }

  /** the choice on one movement: OWN, INVESTMENT, NONE (not a transfer) or AUTO (back to the detection) */
  public record MovementRequest(String kind) {
  }

  public record MovementAnswer(long id, boolean internalTransfer, TransferKind transferKind,
                               TransferReason transferReason, boolean transferByHand) {
  }

  private final EntityManager em;
  private final TransferRuleRepository rules;
  private final DerivedAccountRepository derived;

  public Transfers(EntityManager em, TransferRuleRepository rules, DerivedAccountRepository derived) {
    this.em = em;
    this.rules = rules;
    this.derived = derived;
  }

  /** in its own transaction when the import has none (a call from inside this class would skip the proxy) */
  @EventListener
  @Transactional
  public void movementsChanged(AccountBalancesChanged event) {
    run(true);
  }

  /** the detection on every movement; what changes is written; the answer counts what is there now */
  @Transactional
  public Overview detect() {
    return run(true);
  }

  @Transactional(readOnly = true)
  public Overview overview() {
    return run(false);
  }

  private Overview run(boolean write) {
    List<BankTransaction> rows = em.createQuery("SELECT t FROM BankTransaction t WHERE t.source <> :derived "
        + "ORDER BY t.datetime, t.id", BankTransaction.class)
        .setParameter("derived", BankTransaction.Source.DERIVED).getResultList();
    List<DerivedAccount> readers = derived.findAll();
    List<TransferDetector.Row> input = new ArrayList<>(rows.size());
    for (BankTransaction t : rows) {
      boolean manual = t.getTransferSource() == TransferSource.MANUAL;
      input.add(new TransferDetector.Row(t.getId(), t.getAccount(),
          t.getDatetime() == null ? null : t.getDatetime().toLocalDateTime(), t.getDescription(), t.getAmount(),
          t.getCurrency(), manual, manual ? t.getTransferKind() : null,
          readers.stream().anyMatch(d -> DerivedAccounts.isTransferOf(d, t))));
    }
    List<TransferRule> all = rules.findAll();
    TransferDetector.Result result = TransferDetector.detect(input, all.stream()
        .map(r -> new TransferDetector.Rule(r.getPattern(), r.getMatch(),
            r.getKind() == TransferRule.Kind.NONE ? null : TransferKind.valueOf(r.getKind().name()), r.getValidFrom()))
        .toList());
    long own = 0;
    long investment = 0;
    long byHand = 0;
    Map<String, Long> byReason = new TreeMap<>();
    for (BankTransaction t : rows) {
      TransferDetector.Decision d = result.decisions().get(t.getId());
      if (write && t.getTransferSource() != TransferSource.MANUAL) {
        TransferSource source = d.reason() == null ? null
            : d.reason() == TransferReason.RULE ? TransferSource.RULE : TransferSource.AUTO;
        if (t.getTransferKind() != d.kind() || t.getTransferReason() != d.reason()
            || !Objects.equals(t.getTransferPair(), d.pair()) || t.getTransferSource() != source
            || t.isInternalTransfer() != (d.kind() != null)) {
          t.setTransferKind(d.kind());
          t.setTransferReason(d.reason());
          t.setTransferPair(d.pair());
          t.setTransferSource(source);
          t.setInternalTransfer(d.kind() != null);
        }
      }
      if (t.getTransferSource() == TransferSource.MANUAL) {
        byHand++;
      }
      if (d.kind() == TransferKind.OWN) {
        own++;
      } else if (d.kind() == TransferKind.INVESTMENT) {
        investment++;
      }
      if (d.kind() != null) {
        byReason.merge(d.reason().name(), 1L, Long::sum);
      }
    }
    if (write) {
      em.flush();
    }
    return new Overview(own, investment, byHand, byReason, result.ownNames(), views(all));
  }

  private static List<RuleView> views(List<TransferRule> all) {
    return all.stream().sorted(Comparator.comparing(TransferRule::getId))
        .map(r -> new RuleView(r.getId(), r.getPattern(), r.getMatch(), r.getKind(), r.getValidFrom())).toList();
  }

  @Transactional
  public Overview addRule(RuleRequest request) {
    if (request == null || request.match() == null || request.kind() == null) {
      throw Checks.bad("BAD_BODY");
    }
    String pattern = TransferDetector.normalize(request.pattern());
    if (pattern.length() < 2 || pattern.length() > 100) {
      throw Checks.bad("PATTERN_INVALID");
    }
    boolean taken = rules.findAll().stream()
        .anyMatch(r -> r.getMatch() == request.match() && TransferDetector.normalize(r.getPattern()).equals(pattern)
            && java.util.Objects.equals(r.getValidFrom(), request.validFrom()));
    if (taken) {
      throw new ApiError(HttpStatus.CONFLICT, "TRANSFER_RULE_EXISTS", "TRANSFER_RULE_EXISTS");
    }
    if (rules.count() >= MAX_RULES) {
      throw Checks.bad("TOO_MANY");
    }
    TransferRule rule = new TransferRule();
    rule.setPattern(pattern);
    rule.setMatch(request.match());
    rule.setKind(request.kind());
    rule.setValidFrom(request.validFrom());
    rule.setCreatedAt(Instant.now());
    rules.saveAndFlush(rule);
    return detect();
  }

  @Transactional
  public Overview deleteRule(long id) {
    TransferRule rule = rules.findById(id).orElseThrow(NoSuchElementException::new);
    rules.delete(rule);
    rules.flush();
    return detect();
  }

  /** the user's choice on one movement (kept by the detection), or back to the detection with AUTO */
  @Transactional
  public MovementAnswer choose(long movementId, MovementRequest request) {
    BankTransaction t = em.find(BankTransaction.class, movementId);
    if (t == null) {
      throw new NoSuchElementException();
    }
    if (t.getSource() == BankTransaction.Source.DERIVED) {
      throw new ApiError(HttpStatus.CONFLICT, "TRANSFER_DERIVED", "TRANSFER_DERIVED");
    }
    String kind = request == null || request.kind() == null ? "" : request.kind();
    switch (kind) {
      case "AUTO" -> t.setTransferSource(null);
      case "NONE" -> manual(t, null);
      case "OWN" -> manual(t, TransferKind.OWN);
      case "INVESTMENT" -> manual(t, TransferKind.INVESTMENT);
      default -> throw Checks.bad("TRANSFER_KIND");
    }
    em.flush();
    detect();
    return new MovementAnswer(t.getId(), t.isInternalTransfer(), t.getTransferKind(), t.getTransferReason(),
        t.getTransferSource() == TransferSource.MANUAL);
  }

  private static void manual(BankTransaction t, TransferKind kind) {
    t.setTransferSource(TransferSource.MANUAL);
    t.setTransferKind(kind);
    t.setTransferReason(TransferReason.MANUAL);
    t.setTransferPair(null);
    t.setInternalTransfer(kind != null);
  }
}
