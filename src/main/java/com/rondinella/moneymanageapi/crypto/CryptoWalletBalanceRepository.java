package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface CryptoWalletBalanceRepository extends JpaRepository<CryptoWalletBalance, Long> {

  List<CryptoWalletBalance> findAllByOrderByWalletIdAscDayAscAssetAsc();

  @Modifying
  @Query("DELETE FROM CryptoWalletBalance b WHERE b.walletId = :walletId AND b.day = :day")
  int deleteDay(@Param("walletId") Long walletId, @Param("day") LocalDate day);
}
