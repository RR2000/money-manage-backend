package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface CryptoMovementRepository extends JpaRepository<CryptoMovement, Long> {

  @Query("SELECT m.key FROM CryptoMovement m")
  List<String> findKeys();

  /** the keys of the rows without the time of their trade */
  @Query("SELECT m.key FROM CryptoMovement m WHERE m.tradedAt IS NULL")
  List<String> findKeysWithoutTime();

  /** the time of the trade on a row that does not have it yet */
  @Modifying
  @Query("UPDATE CryptoMovement m SET m.tradedAt = :time WHERE m.key = :key AND m.tradedAt IS NULL")
  int setTradedAt(@Param("key") String key, @Param("time") LocalDateTime time);
}
