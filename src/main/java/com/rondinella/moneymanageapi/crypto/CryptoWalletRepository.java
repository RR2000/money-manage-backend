package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface CryptoWalletRepository extends JpaRepository<CryptoWallet, Long> {

  List<CryptoWallet> findAllByOrderByIdAsc();

  /** an update, not a save: a wallet deleted while it was read does not come back */
  @Modifying
  @Transactional
  @Query("UPDATE CryptoWallet w SET w.lastRefreshAt = :at, w.lastError = NULL WHERE w.id = :id")
  int refreshed(@Param("id") Long id, @Param("at") Instant at);

  @Modifying
  @Transactional
  @Query("UPDATE CryptoWallet w SET w.lastError = :error WHERE w.id = :id")
  int failed(@Param("id") Long id, @Param("error") String error);
}
