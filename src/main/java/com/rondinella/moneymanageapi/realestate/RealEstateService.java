package com.rondinella.moneymanageapi.realestate;

import com.rondinella.moneymanageapi.assets.Checks;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import com.rondinella.moneymanageapi.realestate.RealEstateTimeline.Estimate;
import com.rondinella.moneymanageapi.realestate.RealEstateTimeline.Point;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Real estate of the user: the property and its cadastral data, and its value over time ({@link RealEstateTimeline}):
 * valuations, OMI quotes per semester, changes of its characteristics from a day on (each with its costs, optionally
 * copied from bank movements) and the user's own factors. What is saved follows the rules of the assets page
 * ({@link Checks}) and {@link RealEstateChecks}; a change on a day that already has one is a 400 CHANGE_DATE_TAKEN, a
 * movement that is not money going out NOT_OUTGOING, a movement already linked to the change ALREADY_LINKED, too many
 * of a kind TOO_MANY; an id that is not there (or not of that property) is a 404.
 */
@Service
public class RealEstateService {

  /** per user */
  static final int MAX_ITEMS = 500;
  /** per property */
  static final int MAX_ROWS = 500;
  /** per change */
  static final int MAX_COSTS = 200;
  /** the most movements a search for costs gives */
  static final int MAX_CANDIDATES = 100;
  /** a search for costs: from at most this many days before the change and after it */
  static final int MAX_DAYS_BEFORE = 1095;
  static final int MAX_DAYS_AFTER = 365;
  /** words in the description of a movement that point at works on a home (Italian bank transfers for tax relief) */
  static final List<String> MARKERS = List.of("ristruttur", "16-bis", "16 bis", "16bis", "bonifico parlante",
      "ecobonus", "superbonus", "riqualificazione energetica", "detrazion");

  public record ChangeRequest(LocalDate effectiveOn, String note, BigDecimal surfaceM2, String energyClass,
                              String condition, String floorLift, String exposure, String building,
                              List<String> extras) {
  }

  /** {@code bankTransactionId}: copy amount, day and description of that movement (the other fields are ignored) */
  public record CostRequest(BigDecimal amount, LocalDate paidOn, String note, Long bankTransactionId) {
  }

  public record QuoteRequest(BigDecimal minPerM2, BigDecimal maxPerM2, String zone) {
  }

  public record ValuationRequest(LocalDate valuedOn, BigDecimal value, String note) {
  }

  public record FactorRequest(String coefficient, String option, BigDecimal factor) {
  }

  /** an estimate without saving anything: these characteristics, this OMI band, these own factors */
  public record EstimateRequest(BigDecimal surfaceM2, BigDecimal minPerM2, BigDecimal maxPerM2, String energyClass,
                                String condition, String floorLift, String exposure, String building,
                                List<String> extras, List<FactorRequest> factors) {
  }

  public record CostView(Long id, BigDecimal amount, String currency, LocalDate paidOn, String note,
                         Long bankTransactionId) {
  }

  /**
   * A change with its costs. {@code gain}: what it added to the estimate on its day (null without an estimate);
   * {@code spent}: its costs in the currency of the property; {@code otherCosts}: costs in another currency or without
   * an amount, not in {@code spent}.
   */
  public record ChangeView(Long id, LocalDate effectiveOn, String note, BigDecimal surfaceM2, String energyClass,
                           String condition, String floorLift, String exposure, String building, List<String> extras,
                           List<CostView> costs, BigDecimal gain, BigDecimal spent, int otherCosts) {
  }

  public record QuoteView(int year, int half, LocalDate start, BigDecimal minPerM2, BigDecimal maxPerM2, String zone,
                          String source) {
  }

  /** where the property is for OMI and which row of the quotes is its own; {@code auto}: read them from the site */
  public record OmiSettings(String province, String zone, String band, String type, String condition, Boolean auto) {
  }

  public record FactorView(String coefficient, String option, BigDecimal factor) {
  }

  /**
   * Everything the page of a property shows. {@code value}: the value of the whole property today and {@code kind} the
   * point it comes from (null: it does not count today); {@code ownedValue}: times the share owned; {@code estimate}:
   * the estimate of today with its breakdown (null without a surface or a quote).
   */
  public record Details(RealEstate realEstate, BigDecimal value, String kind, BigDecimal ownedValue, Estimate estimate,
                        List<Point> points, List<ChangeView> changes, List<QuoteView> quotes,
                        List<RealEstateValuation> valuations, List<FactorView> factors,
                        List<RealEstateCoefficients.Coefficient> coefficients) {
  }

  /** a movement that could be a cost of the change; {@code marker}: its description speaks of works on a home */
  public record Candidate(Long id, LocalDate date, BigDecimal amount, String currency, String description,
                          boolean marker, boolean linked) {
  }

  public record Candidates(LocalDate from, LocalDate to, BigDecimal min, List<Candidate> movements) {
  }

  private final RealEstateRepository realEstateRepository;
  private final RealEstateValuationRepository valuations;
  private final RealEstateOmiQuoteRepository quotes;
  private final RealEstateChangeRepository changes;
  private final RealEstateCostRepository costs;
  private final RealEstateFactorRepository factors;
  private final RealEstateMovements movements;

  public RealEstateService(RealEstateRepository realEstateRepository, RealEstateValuationRepository valuations,
                           RealEstateOmiQuoteRepository quotes, RealEstateChangeRepository changes,
                           RealEstateCostRepository costs, RealEstateFactorRepository factors,
                           RealEstateMovements movements) {
    this.realEstateRepository = realEstateRepository;
    this.valuations = valuations;
    this.quotes = quotes;
    this.changes = changes;
    this.costs = costs;
    this.factors = factors;
    this.movements = movements;
  }

  private static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }

  public List<RealEstate> findAll() {
    return realEstateRepository.findAll();
  }

  public RealEstate findById(Long id) {
    return realEstateRepository.findById(id)
        .orElseThrow(() -> new NoSuchElementException("RealEstate not found: " + id));
  }

  /** the timeline of every property of the user, by id (for the assets and the net worth) */
  @Transactional(readOnly = true)
  public Map<Long, RealEstateTimeline> timelines() {
    List<RealEstate> all = realEstateRepository.findAll();
    Map<Long, List<RealEstateValuation>> v = valuations.findAll().stream()
        .collect(Collectors.groupingBy(RealEstateValuation::getRealEstateId));
    Map<Long, List<RealEstateOmiQuote>> q = quotes.findAll().stream()
        .collect(Collectors.groupingBy(RealEstateOmiQuote::getRealEstateId));
    Map<Long, List<RealEstateChange>> c = changes.findAll().stream()
        .collect(Collectors.groupingBy(RealEstateChange::getRealEstateId));
    Map<Long, Map<String, BigDecimal>> f = new HashMap<>();
    for (RealEstateFactor factor : factors.findAll()) {
      f.computeIfAbsent(factor.getRealEstateId(), k -> new HashMap<>())
          .put(RealEstateTimeline.key(factor.getCoefficient(), factor.getOptionCode()), factor.getFactor());
    }
    Map<Long, RealEstateTimeline> timelines = new HashMap<>();
    for (RealEstate estate : all) {
      timelines.put(estate.getId(), new RealEstateTimeline(estate, v.getOrDefault(estate.getId(), List.of()),
          q.getOrDefault(estate.getId(), List.of()), c.getOrDefault(estate.getId(), List.of()),
          f.getOrDefault(estate.getId(), Map.of())));
    }
    return timelines;
  }

  private RealEstateTimeline timeline(RealEstate estate) {
    Map<String, BigDecimal> own = new HashMap<>();
    for (RealEstateFactor factor : factors.findByRealEstateId(estate.getId())) {
      own.put(RealEstateTimeline.key(factor.getCoefficient(), factor.getOptionCode()), factor.getFactor());
    }
    return new RealEstateTimeline(estate, valuations.findByRealEstateId(estate.getId()),
        quotes.findByRealEstateId(estate.getId()), changes.findByRealEstateId(estate.getId()), own);
  }

  @Transactional
  public RealEstate save(RealEstateDto dto) {
    if (realEstateRepository.count() >= MAX_ITEMS) {
      throw Checks.bad("TOO_MANY");
    }
    RealEstate entity = new RealEstate();
    fill(entity, dto);
    BigDecimal value = Checks.optionalAmount(dto.getCurrentEstimatedValue());
    if (value == null && entity.getPurchasePrice() == null) {
      throw Checks.bad("AMOUNT_REQUIRED");
    }
    entity = realEstateRepository.save(entity);
    if (value != null) {
      putValuation(entity.getId(), today(), value, null);
    }
    return refresh(entity);
  }

  @Transactional
  public RealEstate update(Long id, RealEstateDto dto) {
    RealEstate entity = findById(id);
    fill(entity, dto);
    BigDecimal value = Checks.optionalAmount(dto.getCurrentEstimatedValue());
    entity = realEstateRepository.save(entity);
    if (value != null) {
      BigDecimal now = timeline(entity).valueOn(today());
      if (now == null || now.compareTo(value) != 0) {
        putValuation(id, today(), value, null);
      }
    }
    return refresh(entity);
  }

  @Transactional
  public void delete(Long id) {
    realEstateRepository.delete(findById(id));
  }

  @Transactional(readOnly = true)
  public Details details(Long id) {
    RealEstate estate = findById(id);
    RealEstateTimeline timeline = timeline(estate);
    LocalDate today = today();
    Point now = timeline.pointOn(today);
    BigDecimal value = now == null ? null : now.value();
    String kind = now == null ? null : now.kind();
    List<RealEstateChange> list = changes.findByRealEstateId(id).stream()
        .sorted(Comparator.comparing(RealEstateChange::getEffectiveOn)).toList();
    Map<Long, List<RealEstateCost>> costsByChange = costs.findByChangeIdIn(list.stream()
            .map(RealEstateChange::getId).toList()).stream()
        .sorted(Comparator.comparing(RealEstateCost::getPaidOn, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(RealEstateCost::getId))
        .collect(Collectors.groupingBy(RealEstateCost::getChangeId));
    String currency = currencyOf(estate);
    List<ChangeView> views = new ArrayList<>();
    for (RealEstateChange c : list) {
      List<RealEstateCost> mine = costsByChange.getOrDefault(c.getId(), List.of());
      BigDecimal spent = BigDecimal.ZERO;
      int other = 0;
      for (RealEstateCost cost : mine) {
        if (cost.getAmount() != null && currency.equals(cost.getCurrency())) {
          spent = spent.add(cost.getAmount());
        } else {
          other++;
        }
      }
      views.add(new ChangeView(c.getId(), c.getEffectiveOn(), c.getNote(), c.getSurfaceM2(), c.getEnergyClass(),
          c.getCondition(), c.getFloorLift(), c.getExposure(), c.getBuilding(), RealEstateTimeline.extras(c.getExtras()),
          mine.stream().map(RealEstateService::view).toList(), timeline.gainOf(c), spent, other));
    }
    List<QuoteView> quoteViews = quotes.findByRealEstateId(id).stream()
        .sorted(Comparator.comparing(RealEstateOmiQuote::start))
        .map(q -> new QuoteView(q.getYear(), q.getHalf(), q.start(), q.getMinPerM2(), q.getMaxPerM2(), q.getZone(),
            q.getSource()))
        .toList();
    List<RealEstateValuation> vals = valuations.findByRealEstateId(id).stream()
        .sorted(Comparator.comparing(RealEstateValuation::getValuedOn)).toList();
    List<FactorView> own = factors.findByRealEstateId(id).stream()
        .map(f -> new FactorView(f.getCoefficient(), f.getOptionCode(), f.getFactor())).toList();
    return new Details(estate, value, kind,
        value == null ? null : RealEstateTimeline.owned(value, estate.getOwnershipPercent()),
        timeline.estimateOn(today), timeline.points(), views, quoteViews, vals, own, RealEstateCoefficients.ALL);
  }

  /** an estimate with what is given, nothing read or saved */
  public Estimate estimate(EstimateRequest request) {
    if (request == null) {
      throw Checks.bad("SURFACE_RANGE");
    }
    BigDecimal surface = RealEstateChecks.surface(request.surfaceM2());
    if (surface == null) {
      throw Checks.bad("SURFACE_RANGE");
    }
    RealEstateChecks.quote(request.minPerM2(), request.maxPerM2());
    RealEstateOmiQuote quote = new RealEstateOmiQuote();
    quote.setMinPerM2(request.minPerM2());
    quote.setMaxPerM2(request.maxPerM2());
    Map<String, BigDecimal> own = new HashMap<>();
    if (request.factors() != null) {
      for (FactorRequest f : request.factors()) {
        FactorView checked = check(f);
        own.put(RealEstateTimeline.key(checked.coefficient(), checked.option()), checked.factor());
      }
    }
    return RealEstateTimeline.estimate(new RealEstateTimeline.Characteristics(surface,
        RealEstateChecks.option(RealEstateCoefficients.ENERGY, request.energyClass()),
        RealEstateChecks.option(RealEstateCoefficients.CONDITION, request.condition()),
        RealEstateChecks.option(RealEstateCoefficients.FLOOR, request.floorLift()),
        RealEstateChecks.option(RealEstateCoefficients.EXPOSURE, request.exposure()),
        RealEstateChecks.option(RealEstateCoefficients.BUILDING, request.building()),
        RealEstateTimeline.extras(RealEstateChecks.extras(request.extras()))), quote, own);
  }

  @Transactional
  public ChangeView addChange(Long id, ChangeRequest request) {
    RealEstate estate = findById(id);
    if (changes.findByRealEstateId(id).size() >= MAX_ROWS) {
      throw Checks.bad("TOO_MANY");
    }
    RealEstateChange change = new RealEstateChange();
    change.setRealEstateId(id);
    fill(change, request);
    RealEstateChange saved = changes.save(change);
    refresh(estate);
    return viewOf(id, saved.getId());
  }

  @Transactional
  public ChangeView updateChange(Long id, Long changeId, ChangeRequest request) {
    RealEstate estate = findById(id);
    RealEstateChange change = changes.findByIdAndRealEstateId(changeId, id).orElseThrow(NoSuchElementException::new);
    fill(change, request);
    changes.save(change);
    refresh(estate);
    return viewOf(id, changeId);
  }

  @Transactional
  public void deleteChange(Long id, Long changeId) {
    RealEstate estate = findById(id);
    changes.delete(changes.findByIdAndRealEstateId(changeId, id).orElseThrow(NoSuchElementException::new));
    changes.flush();
    refresh(estate);
  }

  @Transactional
  public CostView addCost(Long id, Long changeId, CostRequest request) {
    RealEstate estate = findById(id);
    changes.findByIdAndRealEstateId(changeId, id).orElseThrow(NoSuchElementException::new);
    if (request == null) {
      throw Checks.bad("AMOUNT_REQUIRED");
    }
    if (costs.countByChangeId(changeId) >= MAX_COSTS) {
      throw Checks.bad("TOO_MANY");
    }
    RealEstateCost cost = new RealEstateCost();
    cost.setChangeId(changeId);
    if (request.bankTransactionId() != null) {
      BankTransaction t = movements.findById(request.bankTransactionId()).orElseThrow(NoSuchElementException::new);
      if (t.getAmount() == null || t.getAmount().signum() >= 0) {
        throw Checks.bad("NOT_OUTGOING");
      }
      if (costs.existsByChangeIdAndBankTransactionId(changeId, t.getId())) {
        throw Checks.bad("ALREADY_LINKED");
      }
      cost.setBankTransactionId(t.getId());
      cost.setAmount(t.getAmount().negate().setScale(2, RoundingMode.HALF_UP));
      cost.setCurrency(t.getCurrency() == null ? currencyOf(estate) : t.getCurrency().toUpperCase(Locale.ROOT));
      cost.setPaidOn(t.getDatetime().toLocalDateTime().toLocalDate());
      String description = t.getDescription() == null ? null : t.getDescription().strip();
      cost.setNote(description == null || description.isEmpty() ? null
          : description.substring(0, Math.min(description.length(), Checks.MAX_TEXT)));
    } else {
      cost.setAmount(Checks.optionalAmount(request.amount()));
      cost.setCurrency(currencyOf(estate));
      cost.setPaidOn(Checks.past(request.paidOn(), today()));
      cost.setNote(Checks.text(request.note()));
    }
    return view(costs.save(cost));
  }

  @Transactional
  public void deleteCost(Long id, Long changeId, Long costId) {
    findById(id);
    changes.findByIdAndRealEstateId(changeId, id).orElseThrow(NoSuchElementException::new);
    costs.delete(costs.findByIdAndChangeId(costId, changeId).orElseThrow(NoSuchElementException::new));
  }

  /**
   * Movements that could be costs of a change: money going out from {@code daysBefore} days before its day to
   * {@code daysAfter} days after it, of at least {@code min} or with words of works on a home in the description
   * (those first). Read only: nothing is changed.
   */
  @Transactional(readOnly = true)
  public Candidates candidates(Long id, Long changeId, int daysBefore, int daysAfter, BigDecimal min) {
    findById(id);
    RealEstateChange change = changes.findByIdAndRealEstateId(changeId, id).orElseThrow(NoSuchElementException::new);
    if (daysBefore < 0 || daysBefore > MAX_DAYS_BEFORE || daysAfter < 0 || daysAfter > MAX_DAYS_AFTER
        || min == null || min.signum() < 0) {
      throw Checks.bad("WINDOW_RANGE");
    }
    LocalDate from = change.getEffectiveOn().minusDays(daysBefore);
    LocalDate to = change.getEffectiveOn().plusDays(daysAfter);
    Set<Long> linked = new HashSet<>();
    for (RealEstateCost cost : costs.findByChangeIdIn(List.of(changeId))) {
      if (cost.getBankTransactionId() != null) {
        linked.add(cost.getBankTransactionId());
      }
    }
    List<Candidate> found = new ArrayList<>();
    for (BankTransaction t : movements.outgoing(Timestamp.valueOf(from.atStartOfDay()),
        Timestamp.valueOf(to.plusDays(1).atStartOfDay()))) {
      boolean marker = marker(t.getDescription());
      if (marker || t.getAmount().negate().compareTo(min) >= 0) {
        found.add(new Candidate(t.getId(), t.getDatetime().toLocalDateTime().toLocalDate(), t.getAmount(),
            t.getCurrency(), t.getDescription(), marker, linked.contains(t.getId())));
      }
    }
    found.sort(Comparator.comparing(Candidate::marker).reversed().thenComparing(Candidate::amount)
        .thenComparing(Candidate::date));
    return new Candidates(from, to, min, found.stream().limit(MAX_CANDIDATES).toList());
  }

  static boolean marker(String description) {
    if (description == null) {
      return false;
    }
    String text = description.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    return MARKERS.stream().anyMatch(text::contains);
  }

  @Transactional
  public QuoteView putQuote(Long id, int year, int half, QuoteRequest request) {
    RealEstate estate = findById(id);
    RealEstateChecks.semester(year, half, today());
    if (request == null) {
      throw Checks.bad("OMI_RANGE");
    }
    RealEstateChecks.quote(request.minPerM2(), request.maxPerM2());
    RealEstateOmiQuote quote = quotes.findByRealEstateIdAndYearAndHalf(id, year, half).orElseGet(() -> {
      if (quotes.findByRealEstateId(id).size() >= MAX_ROWS) {
        throw Checks.bad("TOO_MANY");
      }
      RealEstateOmiQuote q = new RealEstateOmiQuote();
      q.setRealEstateId(id);
      q.setYear(year);
      q.setHalf(half);
      return q;
    });
    quote.setMinPerM2(request.minPerM2());
    quote.setMaxPerM2(request.maxPerM2());
    quote.setZone(RealEstateChecks.text(request.zone(), 20));
    // typed in by the user: from now on the reading from the site leaves it alone
    quote.setSource(OmiFetch.MANUAL);
    RealEstateOmiQuote saved = quotes.save(quote);
    refresh(estate);
    return new QuoteView(saved.getYear(), saved.getHalf(), saved.start(), saved.getMinPerM2(), saved.getMaxPerM2(),
        saved.getZone(), saved.getSource());
  }

  @Transactional
  public void deleteQuote(Long id, int year, int half) {
    RealEstate estate = findById(id);
    quotes.delete(quotes.findByRealEstateIdAndYearAndHalf(id, year, half).orElseThrow(NoSuchElementException::new));
    quotes.flush();
    refresh(estate);
  }

  /**
   * The OMI place and row of a property. The switch needs province, municipality code, zone and type (OMI_NOT_SET);
   * codes: OMI_PROVINCE (two letters), OMI_ZONE (letters and digits, at most 10), OMI_TYPE, OMI_CONDITION,
   * TEXT_TOO_LONG (band, 200).
   */
  @Transactional
  public OmiSettings putOmiSettings(Long id, OmiSettings request) {
    RealEstate estate = findById(id);
    if (request == null) {
      throw Checks.bad("OMI_NOT_SET");
    }
    String province = request.province() == null || request.province().isBlank() ? null
        : request.province().strip().toUpperCase(Locale.ROOT);
    if (province != null && !province.matches("[A-Z]{2}")) {
      throw Checks.bad("OMI_PROVINCE");
    }
    String zone = request.zone() == null || request.zone().isBlank() ? null
        : request.zone().strip().toUpperCase(Locale.ROOT);
    if (zone != null && !zone.matches("[A-Z0-9]{1,10}")) {
      throw Checks.bad("OMI_ZONE");
    }
    String type = OmiFetch.type(request.type());
    boolean auto = Boolean.TRUE.equals(request.auto());
    if (auto && (province == null || zone == null || type == null || estate.getMunicipalityCode() == null)) {
      throw Checks.bad("OMI_NOT_SET");
    }
    estate.setOmiProvince(province);
    estate.setOmiZone(zone);
    estate.setOmiBand(RealEstateChecks.text(request.band(), 200));
    estate.setOmiType(type);
    estate.setOmiCondition(OmiFetch.condition(request.condition()));
    estate.setOmiAuto(auto);
    realEstateRepository.save(estate);
    return new OmiSettings(province, zone, estate.getOmiBand(), type, estate.getOmiCondition(), estate.isOmiAuto());
  }

  /** after quotes were added from outside (the reading from the site) */
  @Transactional
  public void refreshValue(Long id) {
    realEstateRepository.findById(id).ifPresent(this::refresh);
  }

  /** a valuation of the user on a day (the one already on that day is replaced) */
  @Transactional
  public RealEstateValuation addValuation(Long id, ValuationRequest request) {
    RealEstate estate = findById(id);
    if (request == null || request.valuedOn() == null) {
      throw Checks.bad("DATE_REQUIRED");
    }
    LocalDate day = Checks.past(request.valuedOn(), today());
    if (valuations.findByRealEstateId(id).size() >= MAX_ROWS
        && valuations.findByRealEstateIdAndValuedOn(id, day).isEmpty()) {
      throw Checks.bad("TOO_MANY");
    }
    RealEstateValuation saved = putValuation(id, day, Checks.amount(request.value()), Checks.text(request.note()));
    refresh(estate);
    return saved;
  }

  @Transactional
  public void deleteValuation(Long id, Long valuationId) {
    RealEstate estate = findById(id);
    RealEstateValuation v = valuations.findById(valuationId)
        .filter(x -> x.getRealEstateId().equals(id)).orElseThrow(NoSuchElementException::new);
    valuations.delete(v);
    valuations.flush();
    refresh(estate);
  }

  /** the user's own factors of a property: the whole list, replacing the one before */
  @Transactional
  public List<FactorView> putFactors(Long id, List<FactorRequest> requests) {
    RealEstate estate = findById(id);
    List<FactorView> checked = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (FactorRequest r : requests == null ? List.<FactorRequest>of() : requests) {
      FactorView f = check(r);
      if (seen.add(RealEstateTimeline.key(f.coefficient(), f.option()))) {
        checked.add(f);
      }
    }
    factors.deleteAll(factors.findByRealEstateId(id));
    factors.flush();
    for (FactorView f : checked) {
      RealEstateFactor row = new RealEstateFactor();
      row.setRealEstateId(id);
      row.setCoefficient(f.coefficient());
      row.setOptionCode(f.option());
      row.setFactor(f.factor());
      factors.save(row);
    }
    refresh(estate);
    return checked;
  }

  private static FactorView check(FactorRequest r) {
    if (r == null || r.coefficient() == null || RealEstateCoefficients.get(r.coefficient()) == null) {
      throw Checks.bad("OPTION");
    }
    String option = RealEstateChecks.option(r.coefficient(), r.option());
    if (option == null) {
      throw Checks.bad("OPTION");
    }
    return new FactorView(r.coefficient(), option, RealEstateChecks.factor(r.factor()));
  }

  private RealEstateValuation putValuation(Long id, LocalDate day, BigDecimal value, String note) {
    RealEstateValuation v = valuations.findByRealEstateIdAndValuedOn(id, day).orElseGet(RealEstateValuation::new);
    v.setRealEstateId(id);
    v.setValuedOn(day);
    v.setValue(value);
    v.setSource(RealEstateValuation.MANUAL);
    v.setNote(note);
    return valuations.saveAndFlush(v);
  }

  /** keeps {@code current_estimated_value} at the value of today, for reference */
  private RealEstate refresh(RealEstate estate) {
    BigDecimal now = timeline(estate).valueOn(today());
    if (now != null && (estate.getCurrentEstimatedValue() == null
        || now.compareTo(estate.getCurrentEstimatedValue()) != 0)) {
      estate.setCurrentEstimatedValue(now);
      return realEstateRepository.save(estate);
    }
    return estate;
  }

  private ChangeView viewOf(Long id, Long changeId) {
    return details(id).changes().stream().filter(c -> c.id().equals(changeId)).findFirst()
        .orElseThrow(NoSuchElementException::new);
  }

  private void fill(RealEstateChange change, ChangeRequest request) {
    if (request == null || request.effectiveOn() == null) {
      throw Checks.bad("DATE_REQUIRED");
    }
    LocalDate day = Checks.past(request.effectiveOn(), today());
    if (changes.existsByRealEstateIdAndEffectiveOnAndIdNot(change.getRealEstateId(), day,
        change.getId() == null ? -1L : change.getId())) {
      throw Checks.bad("CHANGE_DATE_TAKEN");
    }
    change.setEffectiveOn(day);
    change.setNote(Checks.text(request.note()));
    change.setSurfaceM2(RealEstateChecks.surface(request.surfaceM2()));
    change.setEnergyClass(RealEstateChecks.option(RealEstateCoefficients.ENERGY, request.energyClass()));
    change.setCondition(RealEstateChecks.option(RealEstateCoefficients.CONDITION, request.condition()));
    change.setFloorLift(RealEstateChecks.option(RealEstateCoefficients.FLOOR, request.floorLift()));
    change.setExposure(RealEstateChecks.option(RealEstateCoefficients.EXPOSURE, request.exposure()));
    change.setBuilding(RealEstateChecks.option(RealEstateCoefficients.BUILDING, request.building()));
    change.setExtras(RealEstateChecks.extras(request.extras()));
  }

  private static void fill(RealEstate entity, RealEstateDto dto) {
    if (dto == null) {
      throw Checks.bad("NAME_REQUIRED");
    }
    LocalDate today = today();
    entity.setName(Checks.name(dto.getName()));
    entity.setAddress(Checks.text(dto.getAddress()));
    entity.setPurchaseDate(Checks.date(dto.getPurchaseDate(), today));
    entity.setPurchasePrice(Checks.optionalAmount(dto.getPurchasePrice()));
    entity.setMonthlyRent(Checks.optionalAmount(dto.getMonthlyRent()));
    entity.setMonthlyExpenses(Checks.optionalAmount(dto.getMonthlyExpenses()));
    entity.setCurrency(Checks.currency(dto.getCurrency()));
    entity.setMunicipality(RealEstateChecks.text(dto.getMunicipality(), 100));
    entity.setMunicipalityCode(RealEstateChecks.municipalityCode(dto.getMunicipalityCode()));
    entity.setCadastralSheet(RealEstateChecks.cadastralId(dto.getCadastralSheet()));
    entity.setCadastralParcel(RealEstateChecks.cadastralId(dto.getCadastralParcel()));
    entity.setCadastralSubunit(RealEstateChecks.cadastralId(dto.getCadastralSubunit()));
    entity.setCadastralCategory(RealEstateChecks.category(dto.getCadastralCategory()));
    entity.setCadastralClass(RealEstateChecks.cadastralClass(dto.getCadastralClass()));
    entity.setCadastralRooms(RealEstateChecks.rooms(dto.getCadastralRooms()));
    entity.setCadastralSurfaceM2(RealEstateChecks.surface(dto.getCadastralSurfaceM2()));
    entity.setSurfaceExclUncoveredM2(RealEstateChecks.surface(dto.getSurfaceExclUncoveredM2()));
    entity.setCadastralIncome(Checks.optionalAmount(dto.getCadastralIncome()));
    entity.setOwnershipPercent(RealEstateChecks.share(dto.getOwnershipPercent()));
    entity.setFloor(RealEstateChecks.text(dto.getFloor(), 50));
    entity.setYearBuilt(RealEstateChecks.year(dto.getYearBuilt(), today));
  }

  private static String currencyOf(RealEstate estate) {
    return estate.getCurrency() == null || estate.getCurrency().isBlank() ? "EUR"
        : estate.getCurrency().strip().toUpperCase(Locale.ROOT);
  }

  private static CostView view(RealEstateCost c) {
    return new CostView(c.getId(), c.getAmount(), c.getCurrency(), c.getPaidOn(), c.getNote(), c.getBankTransactionId());
  }
}
