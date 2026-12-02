package com.rondinella.moneymanageapi.fire;

import com.rondinella.moneymanageapi.banktransactions.AccountPages;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * FIRE ({@link Fire}): GET the settings, the facts from the data and the FI dates; POST /preview the same with other
 * settings, nothing saved (the "what if"); PUT /settings saves them. Errors with a code: FIRE_BIRTH_DATE,
 * FIRE_EXPENSES, FIRE_MONTHS, FIRE_WITHDRAWAL_RATE, FIRE_SAVING, FIRE_SAVING_INCREASE, FIRE_RATE, FIRE_RATE_ORDER,
 * FIRE_PENSION, FIRE_PENSION_AGE, FIRE_TOO_MANY.
 */
@RestController
@RequestMapping(path = "/api/fire", produces = "application/json")
public class FireController {

  private final Fire fire;

  public FireController(Fire fire) {
    this.fire = fire;
  }

  @GetMapping
  public Fire.Answer get() {
    return fire.get(today());
  }

  @PostMapping("/preview")
  public Fire.Answer preview(@RequestBody Fire.Settings settings) {
    return fire.preview(settings, today());
  }

  @PutMapping("/settings")
  public Fire.Answer save(@RequestBody Fire.Settings settings) {
    return fire.save(settings, today());
  }

  private static LocalDate today() {
    return LocalDate.now(AccountPages.ZONE);
  }
}
