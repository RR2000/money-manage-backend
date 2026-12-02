package com.rondinella.moneymanageapi.realestate;

import com.rondinella.moneymanageapi.auth.User;
import com.rondinella.moneymanageapi.auth.UserRepository;
import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import com.rondinella.moneymanageapi.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads the OMI quotes of a property from the Agenzia delle Entrate site ({@link OmiSite}) and keeps them as quotes of
 * the property (source OMI_AUTO), for a property with the switch on and its OMI place and row set (province,
 * municipality code, zone, type, condition).
 * <ul>
 *   <li>The semesters wanted: from the one of the purchase date (only the newest without a purchase date) to the newest
 *   on the site. Only the ones without a quote are read: a quote already there, the user's or one read before, is
 *   never touched (and the user's is never overwritten, also later).</li>
 *   <li>For each: the zones of the municipality in that semester (the site's id of the zone can change), the zone with
 *   the property's code, then its quotes and the row of the type and condition. Two requests a semester, one after the
 *   other with a pause.</li>
 *   <li>Once a month (the 3rd at 05:40, Europe/Rome) for every user, and when the user asks. A semester comes out twice
 *   a year, so most months it is one request per province, to see the semesters, and nothing more.</li>
 *   <li>The outcome goes on the property: when, and OK or a code (UNREACHABLE, HTTP_..., BAD_PAGE, NO_DATA, NO_ZONE,
 *   NO_ROW, NOT_SET). A semester that fails stops the reading; the ones read before it stay.</li>
 * </ul>
 */
@Service
public class OmiFetch {

  private static final Logger log = LoggerFactory.getLogger(OmiFetch.class);
  public static final String AUTO = "OMI_AUTO";
  public static final String MANUAL = "MANUAL";
  /** at most this many semesters read at once (12 years): the first reading of an old purchase */
  static final int MAX_SEMESTERS = 24;

  /** {@code added}: semesters read and saved; {@code status}: OK or the code of what went wrong */
  public record Result(int added, int alreadyThere, String status, Instant checkedAt) {
  }

  private final OmiSite site;
  private final RealEstateRepository estates;
  private final RealEstateOmiQuoteRepository quotes;
  private final UserRepository users;
  private final RealEstateService realEstateService;
  private final TransactionTemplate tx;
  private final boolean enabled;

  public OmiFetch(OmiSite site, RealEstateRepository estates, RealEstateOmiQuoteRepository quotes,
                  UserRepository users, RealEstateService realEstateService, PlatformTransactionManager transactions,
                  @Value("${app.omi.enabled:true}") boolean enabled) {
    this.site = site;
    this.estates = estates;
    this.quotes = quotes;
    this.users = users;
    this.realEstateService = realEstateService;
    this.tx = new TransactionTemplate(transactions);
    this.enabled = enabled;
  }

  public boolean enabled() {
    return enabled;
  }

  @Scheduled(cron = "${app.omi.cron:0 40 5 3 * *}", zone = "Europe/Rome")
  public void monthly() {
    if (!enabled) {
      return;
    }
    Map<String, List<String>> semesters = new HashMap<>();
    int added = 0;
    for (User user : users.findAll()) {
      String schema = TenantContext.schemaOf(user.getId());
      try {
        added += TenantContext.runAs(schema, () -> {
          int n = 0;
          for (RealEstate e : estates.findAll()) {
            if (e.isOmiAuto()) {
              n += fetch(e.getId(), semesters).added();
            }
          }
          return n;
        });
      } catch (RuntimeException e) {
        log.warn("OMI: monthly reading failed for a user ({})", e.getClass().getSimpleName());
      }
    }
    log.info("OMI: monthly reading, {} new semesters", added);
  }

  /** reads now the semesters missing for a property of the current user */
  public Result fetch(Long id) {
    return fetch(id, new HashMap<>());
  }

  /** {@code semesters}: the semesters of each province already asked in this run */
  Result fetch(Long id, Map<String, List<String>> semesters) {
    RealEstate e = estates.findById(id).orElseThrow();
    if (!enabled) {
      return save(e, 0, 0, "OFF");
    }
    if (e.getOmiProvince() == null || e.getMunicipalityCode() == null || e.getOmiZone() == null
        || e.getOmiType() == null) {
      return save(e, 0, 0, "NOT_SET");
    }
    String province = e.getOmiProvince();
    String condition = e.getOmiCondition() == null ? "NORMALE" : e.getOmiCondition();
    int added = 0;
    int there = 0;
    try {
      List<String> all = semesters.computeIfAbsent(province, site::semesters);
      Set<String> have = new HashSet<>();
      for (RealEstateOmiQuote q : quotes.findByRealEstateId(id)) {
        have.add(q.getYear() + "" + q.getHalf());
      }
      String first = e.getPurchaseDate() == null ? all.getFirst() : semesterOf(e.getPurchaseDate());
      List<String> wanted = all.stream().filter(s -> s.compareTo(first) >= 0).sorted().toList();
      if (wanted.size() > MAX_SEMESTERS) {
        wanted = wanted.subList(wanted.size() - MAX_SEMESTERS, wanted.size());
      }
      for (String s : wanted) {
        if (have.contains(s)) {
          there++;
          continue;
        }
        Optional<OmiSite.Zone> zone = site.zones(province, e.getMunicipalityCode(), s).stream()
            .filter(z -> z.code().equalsIgnoreCase(e.getOmiZone())).findFirst();
        if (zone.isEmpty()) {
          return save(e, added, there, "NO_ZONE");
        }
        Optional<OmiSite.Row> row = site.quotes(province, e.getMunicipalityCode(), s, zone.get()).stream()
            .filter(r -> r.type().equalsIgnoreCase(e.getOmiType()) && r.condition().equalsIgnoreCase(condition))
            .findFirst();
        if (row.isEmpty()) {
          return save(e, added, there, "NO_ROW");
        }
        if (store(id, s, row.get(), zone.get().code())) {
          added++;
        } else {
          there++;
        }
      }
      return save(e, added, there, "OK");
    } catch (OmiSite.SiteException ex) {
      log.warn("OMI: reading stopped ({})", ex.code());
      return save(e, added, there, ex.code());
    }
  }

  /** a quote of a semester, unless one is already there (the user may have typed it meanwhile) */
  private boolean store(Long id, String semester, OmiSite.Row row, String zone) {
    int year = Integer.parseInt(semester.substring(0, 4));
    int half = Integer.parseInt(semester.substring(4));
    if (RealEstateOmiQuote.start(year, half).isAfter(LocalDate.now(AccountPages.ZONE))
        || row.saleMin().signum() <= 0 || row.saleMax().compareTo(row.saleMin()) < 0) {
      return false;
    }
    Boolean saved = tx.execute(status -> {
      if (quotes.findByRealEstateIdAndYearAndHalf(id, year, half).isPresent()) {
        return false;
      }
      RealEstateOmiQuote q = new RealEstateOmiQuote();
      q.setRealEstateId(id);
      q.setYear(year);
      q.setHalf(half);
      q.setMinPerM2(row.saleMin());
      q.setMaxPerM2(row.saleMax());
      q.setZone(zone);
      q.setSource(AUTO);
      quotes.save(q);
      return true;
    });
    return Boolean.TRUE.equals(saved);
  }

  private Result save(RealEstate e, int added, int there, String status) {
    Instant now = Instant.now();
    if (added > 0) {
      realEstateService.refreshValue(e.getId());
    }
    tx.executeWithoutResult(s -> estates.findById(e.getId()).ifPresent(fresh -> {
      fresh.setOmiCheckedAt(now);
      fresh.setOmiStatus(status);
      estates.save(fresh);
    }));
    if (!"OK".equals(status) && !"OFF".equals(status) && !"NOT_SET".equals(status)) {
      log.warn("OMI: a property stopped at {} ({} added)", status, added);
    }
    return new Result(added, there, status, now);
  }

  static String semesterOf(LocalDate day) {
    return day.getYear() + (day.getMonthValue() <= 6 ? "1" : "2");
  }

  /** the rows a property can follow (the OMI types of homes) and their conditions */
  public static final List<String> TYPES = List.of("Abitazioni civili", "Abitazioni di tipo economico",
      "Abitazioni signorili", "Abitazioni tipiche dei luoghi", "Ville e Villini", "Box", "Posti auto coperti",
      "Posti auto scoperti", "Autorimesse");
  public static final List<String> CONDITIONS = List.of("NORMALE", "OTTIMO", "SCADENTE");

  static String type(String type) {
    if (type == null || type.isBlank()) {
      return null;
    }
    return TYPES.stream().filter(t -> t.equalsIgnoreCase(type.strip())).findFirst()
        .orElseThrow(() -> com.rondinella.moneymanageapi.assets.Checks.bad("OMI_TYPE"));
  }

  static String condition(String condition) {
    if (condition == null || condition.isBlank()) {
      return null;
    }
    String c = condition.strip().toUpperCase(Locale.ROOT);
    if (!CONDITIONS.contains(c)) {
      throw com.rondinella.moneymanageapi.assets.Checks.bad("OMI_CONDITION");
    }
    return c;
  }
}
