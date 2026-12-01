package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A value of a property on a day: the user's own (MANUAL) or the one it had before the timeline (MIGRATED). */
@Getter
@Setter
@Entity
public class RealEstateValuation {
  public static final String MANUAL = "MANUAL";
  public static final String MIGRATED = "MIGRATED";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long realEstateId;
  LocalDate valuedOn;
  BigDecimal value;
  String source;
  String note;
}
