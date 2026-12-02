package com.rondinella.moneymanageapi.realestate;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/** The user's own factor for an option of a coefficient, for one property (instead of the default). */
@Getter
@Setter
@Entity
public class RealEstateFactor {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Long realEstateId;
  String coefficient;
  String optionCode;
  BigDecimal factor;
}
