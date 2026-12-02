package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What a property is like from a day on. Every field is a change from that day; null: as before. {@code extras}:
 * comma-separated option codes of {@link RealEstateCoefficients#EXTRAS}, "" for none.
 */
@Getter
@Setter
@Entity
public class RealEstateChange {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long realEstateId;
  LocalDate effectiveOn;
  String note;
  BigDecimal surfaceM2;
  String energyClass;
  String condition;
  String floorLift;
  String exposure;
  String building;
  String extras;
}
