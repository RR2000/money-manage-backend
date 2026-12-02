package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface CryptoMovementRepository extends JpaRepository<CryptoMovement, Long> {

  @Query("SELECT m.key FROM CryptoMovement m")
  List<String> findKeys();
}
