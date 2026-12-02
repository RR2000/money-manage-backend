package com.rondinella.moneymanageapi.realestate;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What is saved of a property. {@code currentEstimatedValue}: a value of today (it becomes a valuation of today when it
 * differs from the value the timeline gives today); left out, nothing changes.
 */
@Getter
@Setter
@NoArgsConstructor
public class RealEstateDto {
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

  public RealEstateDto(Long id, String name, String address, LocalDate purchaseDate, BigDecimal purchasePrice,
                       BigDecimal currentEstimatedValue, BigDecimal monthlyRent, BigDecimal monthlyExpenses,
                       String currency) {
    this.id = id;
    this.name = name;
    this.address = address;
    this.purchaseDate = purchaseDate;
    this.purchasePrice = purchasePrice;
    this.currentEstimatedValue = currentEstimatedValue;
    this.monthlyRent = monthlyRent;
    this.monthlyExpenses = monthlyExpenses;
    this.currency = currency;
  }
}
