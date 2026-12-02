package com.rondinella.moneymanageapi.savings;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

@Hidden
public interface DerivedAccountRepository extends JpaRepository<DerivedAccount, Long> {
  List<DerivedAccount> findBySourceAccount(String sourceAccount);

  Optional<DerivedAccount> findByNameIgnoreCase(String name);

  boolean existsBySourceAccount(String sourceAccount);
}
