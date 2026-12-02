package com.rondinella.moneymanageapi.fire;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;

@Hidden
public interface FireSettingsRepository extends JpaRepository<FireSettings, Long> {
}
