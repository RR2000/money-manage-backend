package com.rondinella.moneymanageapi.inflation;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * Real Italian inflation ({@link Inflation}): GET the source, the last 12 months, the 10 and 20-year averages and the
 * plan's default; GET /index?from=yyyy-MM the monthly index (to show values in euro of today).
 */
@RestController
@RequestMapping(path = "/api/inflation", produces = "application/json")
public class InflationController {

  private final Inflation inflation;

  public InflationController(Inflation inflation) {
    this.inflation = inflation;
  }

  @GetMapping
  public Inflation.Info info() {
    return inflation.info();
  }

  @GetMapping("/index")
  public Map<String, Object> index(@RequestParam(defaultValue = "2000-01") YearMonth from) {
    List<Inflation.Point> points = inflation.points(from);
    return Map.of("source", Inflation.SOURCE, "points", points);
  }
}
