package com.rondinella.moneymanageapi.taxes;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.brokertransactions.BrokerTransactionRepository;
import com.rondinella.moneymanageapi.categories.Category;
import com.rondinella.moneymanageapi.categories.CategoryRepository;
import com.rondinella.moneymanageapi.crypto.Crypto;
import com.rondinella.moneymanageapi.crypto.CryptoMovement;
import com.rondinella.moneymanageapi.crypto.CryptoPortfolio;
import com.rondinella.moneymanageapi.investments.Portfolio;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The taxes on realised gains of the user (see {@link TaxRules}): the liabilities of the sales at the broker (source
 * {@link #BROKER}) and at the crypto sources, closed by the F24 payment found among the movements or by hand; the regime
 * of every source; and the latent taxes of what is held (for information: they are not in the net worth).
 * <p>
 * The F24 payment: a movement out in euro, not an internal transfer, in a category named as in {@link #TAX_CATEGORIES}
 * ("Tasse") or with "F24" in its description ("delega F24").
 */
@Service
public class Taxes {

  /** the source of the broker's trades (the Degiro import) */
  public static final String BROKER = "DEGIRO";
  static final Set<String> TAX_CATEGORIES = Set.of("tasse", "taxes", "imposte");
  static final Pattern F24 = Pattern.compile("(^|[^A-Za-z0-9])F24([^0-9]|$)", Pattern.CASE_INSENSITIVE);
  static final int MAX_SOURCE = 20;

  /** the regime of one source; {@code set}: chosen by the user (else the default, DECLARATIVE) */
  public record RegimeView(String source, TaxRules.Category category, TaxRules.Regime regime, boolean set) {
  }

  /**
   * What selling everything today would cost in taxes, for information: securities (the positive gain of each
   * position at 26%) and crypto (the unrealised gain of all of it at the crypto rate of this year).
   */
  public record Latent(BigDecimal securitiesGain, BigDecimal securitiesTax, BigDecimal cryptoGain, BigDecimal cryptoRate,
                       BigDecimal cryptoTax, BigDecimal total) {
  }

  /** {@code open}: what is owed today on the open liabilities together */
  public record Overview(LocalDate today, List<TaxRules.Liability> liabilities, BigDecimal open,
                         List<RegimeView> regimes, Latent latent) {
  }

  /** a liability by hand: {@code paid} true with the day it was paid, false to keep it open */
  public record LiabilityRequest(Boolean paid, LocalDate paidOn) {
  }

  public record RegimeRequest(String regime) {
  }

  private final Portfolio portfolio;
  private final BrokerTransactionRepository brokerTransactions;
  private final Crypto crypto;
  private final CategoryRepository categories;
  private final TaxRegimeRepository regimes;
  private final TaxLiabilityStateRepository states;
  private final EntityManager em;

  public Taxes(Portfolio portfolio, BrokerTransactionRepository brokerTransactions, @Lazy Crypto crypto,
               CategoryRepository categories, TaxRegimeRepository regimes, TaxLiabilityStateRepository states,
               EntityManager em) {
    this.portfolio = portfolio;
    this.brokerTransactions = brokerTransactions;
    this.crypto = crypto;
    this.categories = categories;
    this.regimes = regimes;
    this.states = states;
    this.em = em;
  }

  @Transactional(readOnly = true)
  public Overview overview(LocalDate today) {
    Crypto.Snapshot snapshot = crypto.snapshot();
    TaxRules.Ledger ledger = ledger(snapshot, today);
    return new Overview(today, ledger.liabilities(), ledger.owedOn(today), regimeViews(snapshot), latent(snapshot, today));
  }

  /** the liabilities of {@code today} with what is owed on every day */
  @Transactional(readOnly = true)
  public TaxRules.Ledger ledger(LocalDate today) {
    return ledger(crypto.snapshot(), today);
  }

  /** the liabilities of {@code today} with what is owed on every day; {@code snapshot}: the crypto, read once */
  @Transactional(readOnly = true)
  public TaxRules.Ledger ledger(Crypto.Snapshot snapshot, LocalDate today) {
    List<TaxRules.Sale> sales = new ArrayList<>();
    for (Portfolio.Sale s : portfolio.sales()) {
      sales.add(new TaxRules.Sale(s.day(), BROKER, TaxRules.Category.SECURITIES, s.gain()));
    }
    if (!snapshot.movements().isEmpty()) {
      for (CryptoPortfolio.Sale s : CryptoPortfolio.sales(snapshot.movements(), snapshot.prices(), today)) {
        sales.add(new TaxRules.Sale(s.day(), s.source(), TaxRules.Category.CRYPTO, s.gain()));
      }
    }
    if (sales.stream().noneMatch(s -> s.day().getYear() >= TaxRules.FIRST_YEAR)) {
      return TaxRules.ledger(List.of(), Map.of(), List.of(), List.of(), today);
    }
    List<TaxRules.Manual> manual = states.findAll().stream()
        .map(s -> new TaxRules.Manual(s.getTaxYear(), TaxRules.Category.valueOf(s.getCategory()), s.getPaidOn()))
        .toList();
    return TaxRules.ledger(sales, regimeMap(), manual, payments(today), today);
  }

  /** the latent taxes of today; {@code snapshot}: the crypto, read once */
  @Transactional(readOnly = true)
  public Latent latent(Crypto.Snapshot snapshot, LocalDate today) {
    List<BigDecimal> gains = portfolio.unrealisedGains();
    BigDecimal securitiesGain = gains.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal securitiesTax = TaxRules.latentSecurities(gains);
    BigDecimal cryptoGain = BigDecimal.ZERO;
    if (!snapshot.movements().isEmpty()) {
      for (CryptoPortfolio.Holding h : CryptoPortfolio.holdings(snapshot.movements(), snapshot.prices(), today)) {
        if (h.unrealised() != null) {
          cryptoGain = cryptoGain.add(h.unrealised());
        }
      }
    }
    BigDecimal cryptoTax = TaxRules.latentCrypto(cryptoGain, today.getYear());
    return new Latent(TaxRules.money(securitiesGain), securitiesTax, TaxRules.money(cryptoGain),
        TaxRules.rate(TaxRules.Category.CRYPTO, today.getYear()), cryptoTax, securitiesTax.add(cryptoTax));
  }

  /** the regime of a source with sales (or set before); 400 TAX_SOURCE, TAX_REGIME */
  @Transactional
  public RegimeView setRegime(String source, RegimeRequest request) {
    String key = source == null ? "" : source.strip().toUpperCase(Locale.ROOT);
    Map<String, TaxRules.Category> known = sources(crypto.snapshot());
    if (!known.containsKey(key) && !regimes.existsById(key)) {
      throw Checks.bad("TAX_SOURCE");
    }
    TaxRules.Regime regime;
    try {
      regime = TaxRules.Regime.valueOf(request == null || request.regime() == null ? "" : request.regime());
    } catch (IllegalArgumentException e) {
      throw Checks.bad("TAX_REGIME");
    }
    regimes.save(new TaxRegimeSetting(key, regime.name()));
    return new RegimeView(key, known.getOrDefault(key, category(key)), regime, true);
  }

  /**
   * A liability set by hand: paid on a day (not in the future, not before its year) or kept open; 400 TAX_YEAR,
   * TAX_CATEGORY, TAX_PAID_ON.
   */
  @Transactional
  public void setLiability(int year, String category, LiabilityRequest request, LocalDate today) {
    TaxRules.Category c = category(year, category, today);
    if (request == null || request.paid() == null) {
      throw Checks.bad("TAX_PAID_ON");
    }
    LocalDate paidOn = null;
    if (request.paid()) {
      paidOn = request.paidOn();
      if (paidOn == null || paidOn.isAfter(today) || paidOn.getYear() < year) {
        throw Checks.bad("TAX_PAID_ON");
      }
    }
    TaxLiabilityState state = states.findByTaxYearAndCategory(year, c.name()).orElseGet(TaxLiabilityState::new);
    state.setTaxYear(year);
    state.setCategory(c.name());
    state.setPaidOn(paidOn);
    states.save(state);
  }

  /** the liability back to automatic: closed by its payment when there is one */
  @Transactional
  public void resetLiability(int year, String category, LocalDate today) {
    TaxRules.Category c = category(year, category, today);
    states.findByTaxYearAndCategory(year, c.name()).ifPresent(states::delete);
  }

  private static TaxRules.Category category(int year, String category, LocalDate today) {
    if (year < TaxRules.FIRST_YEAR || year > today.getYear()) {
      throw Checks.bad("TAX_YEAR");
    }
    try {
      return TaxRules.Category.valueOf(category == null ? "" : category.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw Checks.bad("TAX_CATEGORY");
    }
  }

  private Map<String, TaxRules.Regime> regimeMap() {
    Map<String, TaxRules.Regime> map = new HashMap<>();
    regimes.findAll().forEach(r -> map.put(r.getSource(), TaxRules.Regime.valueOf(r.getRegime())));
    return map;
  }

  /** the sources with sales: the broker when it has trades, every crypto source */
  private Map<String, TaxRules.Category> sources(Crypto.Snapshot snapshot) {
    Map<String, TaxRules.Category> out = new java.util.LinkedHashMap<>();
    if (!brokerTransactions.findDistinctIsin().isEmpty()) {
      out.put(BROKER, TaxRules.Category.SECURITIES);
    }
    new TreeSet<>(snapshot.movements().stream().map(CryptoMovement::getSource).collect(Collectors.toSet()))
        .forEach(s -> out.put(s, TaxRules.Category.CRYPTO));
    return out;
  }

  private static TaxRules.Category category(String source) {
    return BROKER.equals(source) ? TaxRules.Category.SECURITIES : TaxRules.Category.CRYPTO;
  }

  private List<RegimeView> regimeViews(Crypto.Snapshot snapshot) {
    Map<String, TaxRules.Regime> set = regimeMap();
    Map<String, TaxRules.Category> known = sources(snapshot);
    set.keySet().forEach(s -> known.putIfAbsent(s, category(s)));
    return known.entrySet().stream()
        .map(e -> new RegimeView(e.getKey(), e.getValue(), set.getOrDefault(e.getKey(), TaxRules.Regime.DECLARATIVE),
            set.containsKey(e.getKey())))
        .toList();
  }

  /** a movement out is a tax payment: in a tax category, or with "F24" in its description */
  static boolean taxPayment(boolean taxCategory, String description) {
    return taxCategory || (description != null && F24.matcher(description).find());
  }

  /** a category of tax payments: named as in {@link #TAX_CATEGORIES} ("Tasse"), whatever the case */
  static boolean taxCategory(String name) {
    return name != null && TAX_CATEGORIES.contains(name.strip().toLowerCase(Locale.ROOT));
  }

  /** the movements out that can be an F24 payment, from the first year a tax can be due */
  private List<TaxRules.Payment> payments(LocalDate today) {
    Set<Long> taxCategories = categories.findAll().stream()
        .filter(c -> taxCategory(c.getName()))
        .map(Category::getId).collect(Collectors.toSet());
    List<BankTransaction> rows = em.createQuery("SELECT t FROM BankTransaction t WHERE t.amount < 0 "
            + "AND t.internalTransfer = false AND t.datetime >= :from AND t.datetime < :to", BankTransaction.class)
        .setParameter("from", Timestamp.valueOf(LocalDate.of(TaxRules.FIRST_YEAR + 1, 1, 1).atStartOfDay()))
        .setParameter("to", Timestamp.valueOf(today.plusDays(1).atStartOfDay())).getResultList();
    List<TaxRules.Payment> out = new ArrayList<>();
    for (BankTransaction t : rows) {
      boolean euro = t.getCurrency() == null || "EUR".equalsIgnoreCase(t.getCurrency());
      boolean tax = taxPayment(t.getCategoryId() != null && taxCategories.contains(t.getCategoryId()),
          t.getDescription());
      if (euro && tax && t.getSource() != BankTransaction.Source.DERIVED) {
        out.add(new TaxRules.Payment(t.getId(), t.getDatetime().toLocalDateTime().toLocalDate(), t.getAmount().negate(),
            t.getDescription()));
      }
    }
    return out;
  }
}
