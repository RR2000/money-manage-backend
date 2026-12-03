package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface CryptoWalletTransferRepository extends JpaRepository<CryptoWalletTransfer, Long> {

  List<CryptoWalletTransfer> findAllByOrderByWalletIdAscBlockAscIdAsc();

  @Query("SELECT t.ref FROM CryptoWalletTransfer t WHERE t.walletId = :walletId")
  List<String> refs(@Param("walletId") Long walletId);

  long countByWalletId(Long walletId);
}
