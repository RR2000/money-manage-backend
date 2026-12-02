package com.rondinella.moneymanageapi.realestate;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * Real estate of the user who is logged in, one by one (the totals are in /api/assets): the property and its cadastral
 * data, and its value over time (valuations, OMI quotes, changes with their costs, own factors). See
 * {@link RealEstateTimeline} for how the value of a day is found.
 */
@RestController
@RequestMapping(path = "/api/realestate", produces = "application/json")
public class RealEstateController {

  private final RealEstateService realEstateService;
  private final OmiFetch omiFetch;
  private final OmiSite omiSite;

  public RealEstateController(RealEstateService realEstateService, OmiFetch omiFetch, OmiSite omiSite) {
    this.realEstateService = realEstateService;
    this.omiFetch = omiFetch;
    this.omiSite = omiSite;
  }

  @GetMapping
  public ResponseEntity<List<RealEstate>> getAll() {
    return ResponseEntity.ok(realEstateService.findAll());
  }

  /** the coefficients of the estimate, their options and default factors */
  @GetMapping("/coefficients")
  public ResponseEntity<List<RealEstateCoefficients.Coefficient>> coefficients() {
    return ResponseEntity.ok(RealEstateCoefficients.ALL);
  }

  /** an estimate of what is given, nothing saved */
  @PostMapping("/estimate")
  public ResponseEntity<RealEstateTimeline.Estimate> estimate(@RequestBody RealEstateService.EstimateRequest request) {
    return ResponseEntity.ok(realEstateService.estimate(request));
  }

  @GetMapping("/{id}")
  public ResponseEntity<RealEstate> getById(@PathVariable Long id) {
    return ResponseEntity.ok(realEstateService.findById(id));
  }

  /** the property, its value today with the breakdown, its value over time and everything it comes from */
  @GetMapping("/{id}/details")
  public ResponseEntity<RealEstateService.Details> details(@PathVariable Long id) {
    return ResponseEntity.ok(realEstateService.details(id));
  }

  @PostMapping
  public ResponseEntity<RealEstate> create(@RequestBody RealEstateDto dto) {
    return ResponseEntity.status(HttpStatus.CREATED).body(realEstateService.save(dto));
  }

  @PutMapping("/{id}")
  public ResponseEntity<RealEstate> update(@PathVariable Long id, @RequestBody RealEstateDto dto) {
    return ResponseEntity.ok(realEstateService.update(id, dto));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Void> delete(@PathVariable Long id) {
    realEstateService.delete(id);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/changes")
  public ResponseEntity<RealEstateService.ChangeView> addChange(@PathVariable Long id,
                                                                @RequestBody RealEstateService.ChangeRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(realEstateService.addChange(id, request));
  }

  @PutMapping("/{id}/changes/{changeId}")
  public ResponseEntity<RealEstateService.ChangeView> updateChange(@PathVariable Long id, @PathVariable Long changeId,
                                                                   @RequestBody RealEstateService.ChangeRequest request) {
    return ResponseEntity.ok(realEstateService.updateChange(id, changeId, request));
  }

  @DeleteMapping("/{id}/changes/{changeId}")
  public ResponseEntity<Void> deleteChange(@PathVariable Long id, @PathVariable Long changeId) {
    realEstateService.deleteChange(id, changeId);
    return ResponseEntity.noContent().build();
  }

  /** a cost of a change: an amount, or a bank movement to copy ({@code bankTransactionId}) */
  @PostMapping("/{id}/changes/{changeId}/costs")
  public ResponseEntity<RealEstateService.CostView> addCost(@PathVariable Long id, @PathVariable Long changeId,
                                                            @RequestBody RealEstateService.CostRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(realEstateService.addCost(id, changeId, request));
  }

  @DeleteMapping("/{id}/changes/{changeId}/costs/{costId}")
  public ResponseEntity<Void> deleteCost(@PathVariable Long id, @PathVariable Long changeId,
                                         @PathVariable Long costId) {
    realEstateService.deleteCost(id, changeId, costId);
    return ResponseEntity.noContent().build();
  }

  /** bank movements around the day of a change that could be its costs (read only) */
  @GetMapping("/{id}/changes/{changeId}/candidates")
  public ResponseEntity<RealEstateService.Candidates> candidates(
      @PathVariable Long id, @PathVariable Long changeId,
      @RequestParam(defaultValue = "365") int before, @RequestParam(defaultValue = "90") int after,
      @RequestParam(defaultValue = "1000") BigDecimal min) {
    return ResponseEntity.ok(realEstateService.candidates(id, changeId, before, after, min));
  }

  @PutMapping("/{id}/omi/{year}/{half}")
  public ResponseEntity<RealEstateService.QuoteView> putQuote(@PathVariable Long id, @PathVariable int year,
                                                              @PathVariable int half,
                                                              @RequestBody RealEstateService.QuoteRequest request) {
    return ResponseEntity.ok(realEstateService.putQuote(id, year, half, request));
  }

  @DeleteMapping("/{id}/omi/{year}/{half}")
  public ResponseEntity<Void> deleteQuote(@PathVariable Long id, @PathVariable int year, @PathVariable int half) {
    realEstateService.deleteQuote(id, year, half);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/valuations")
  public ResponseEntity<RealEstateValuation> addValuation(@PathVariable Long id,
                                                          @RequestBody RealEstateService.ValuationRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(realEstateService.addValuation(id, request));
  }

  @DeleteMapping("/{id}/valuations/{valuationId}")
  public ResponseEntity<Void> deleteValuation(@PathVariable Long id, @PathVariable Long valuationId) {
    realEstateService.deleteValuation(id, valuationId);
    return ResponseEntity.noContent().build();
  }

  /** where the property is for the OMI quotes, which row is its own, and whether money reads them from the site */
  @PutMapping("/{id}/omi-settings")
  public ResponseEntity<RealEstateService.OmiSettings> putOmiSettings(@PathVariable Long id,
                                                                     @RequestBody RealEstateService.OmiSettings request) {
    return ResponseEntity.ok(realEstateService.putOmiSettings(id, request));
  }

  /** reads now the semesters missing from the Agenzia delle Entrate site (two requests a semester, a pause between) */
  @PostMapping("/{id}/omi/fetch")
  public ResponseEntity<OmiFetch.Result> fetchOmi(@PathVariable Long id) {
    realEstateService.findById(id);
    return ResponseEntity.ok(omiFetch.fetch(id));
  }

  /** the zones of a municipality in the newest semester on the site, to pick one (2 requests to the site) */
  @GetMapping("/omi/zones")
  public ResponseEntity<List<OmiSite.Zone>> omiZones(@RequestParam String province, @RequestParam String municipality) {
    if (!province.matches("[A-Za-z]{2}") || !municipality.matches("[A-Za-z][0-9]{3}")) {
      throw com.rondinella.moneymanageapi.assets.Checks.bad("OMI_PLACE");
    }
    if (!omiFetch.enabled()) {
      throw new com.rondinella.moneymanageapi.common.ApiError(HttpStatus.SERVICE_UNAVAILABLE, "OMI_OFF",
          "Reading the OMI quotes is off");
    }
    try {
      String p = province.toUpperCase(java.util.Locale.ROOT);
      String m = municipality.toUpperCase(java.util.Locale.ROOT);
      return ResponseEntity.ok(omiSite.zones(p, m, omiSite.semesters(p).getFirst()));
    } catch (OmiSite.SiteException e) {
      throw new com.rondinella.moneymanageapi.common.ApiError(HttpStatus.BAD_GATEWAY, "OMI_" + e.code(),
          "The OMI site did not answer as expected");
    }
  }

  /** the OMI rows a property can follow: types and conditions */
  @GetMapping("/omi/options")
  public ResponseEntity<java.util.Map<String, List<String>>> omiOptions() {
    return ResponseEntity.ok(java.util.Map.of("types", OmiFetch.TYPES, "conditions", OmiFetch.CONDITIONS));
  }

  /** the user's own factors of the property (the whole list) */
  @PutMapping("/{id}/factors")
  public ResponseEntity<List<RealEstateService.FactorView>> putFactors(
      @PathVariable Long id, @RequestBody List<RealEstateService.FactorRequest> requests) {
    return ResponseEntity.ok(realEstateService.putFactors(id, requests));
  }
}
