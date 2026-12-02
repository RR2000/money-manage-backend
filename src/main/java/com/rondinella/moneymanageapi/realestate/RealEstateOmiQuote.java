package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** The OMI quote of the zone of a property for one semester, euro per square metre (half 1: January to June). */
@Getter
@Setter
@Entity
public class RealEstateOmiQuote {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long realEstateId;
  int year;
  int half;
  BigDecimal minPerM2;
  BigDecimal maxPerM2;
  String zone;
  /** MANUAL (typed in by the user) or OMI_AUTO (read from the site, see OmiFetch) */
  String source = "MANUAL";

  /** the first day of the semester */
  public LocalDate start() {
    return start(year, half);
  }

  public static LocalDate start(int year, int half) {
    return LocalDate.of(year, half == 1 ? 1 : 7, 1);
  }
}
