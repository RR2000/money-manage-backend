package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A property of the user, with its cadastral data (all optional). {@link #currentEstimatedValue} is the value on the
 * day of the last save, kept for reference: the value of a day comes from {@link RealEstateTimeline}.
 */
@Getter
@Setter
@Entity
@NoArgsConstructor
public class RealEstate {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  String name;
  String address;
  LocalDate purchaseDate;
  BigDecimal purchasePrice;
  BigDecimal currentEstimatedValue;
  BigDecimal monthlyRent;
  BigDecimal monthlyExpenses;
  String currency;
  String municipality;
  String municipalityCode;
  String cadastralSheet;
  String cadastralParcel;
  String cadastralSubunit;
  String cadastralCategory;
  String cadastralClass;
  BigDecimal cadastralRooms;
  BigDecimal cadastralSurfaceM2;
  BigDecimal surfaceExclUncoveredM2;
  BigDecimal cadastralIncome;
  BigDecimal ownershipPercent;
  String floor;
  Integer yearBuilt;
  /** where the property is for the OMI quotes and which row is its own; omiAuto: read them from the site */
  String omiProvince;
  String omiZone;
  String omiBand;
  String omiType;
  String omiCondition;
  boolean omiAuto;
  Instant omiCheckedAt;
  String omiStatus;
}
