package com.rondinella.moneymanageapi.taxes;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

@Hidden
public interface CryptoTaxRuleRepository extends JpaRepository<CryptoTaxRuleSetting, Short> {
}
