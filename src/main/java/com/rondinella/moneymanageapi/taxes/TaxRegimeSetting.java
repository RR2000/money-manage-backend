package com.rondinella.moneymanageapi.taxes;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** The tax regime of a source of sales, DECLARATIVE or ADMINISTERED (table tax_regime). See {@link TaxRules}. */
@Getter
@Setter
@Entity
@Table(name = "tax_regime")
@AllArgsConstructor
@NoArgsConstructor
public class TaxRegimeSetting {
  @Id
  String source;
  String regime;
}
