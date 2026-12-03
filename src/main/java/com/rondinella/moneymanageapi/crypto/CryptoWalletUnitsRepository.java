package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CryptoWalletUnitsRepository extends JpaRepository<CryptoWalletUnits, Long> {

  Optional<CryptoWalletUnits> findByWalletIdAndContract(Long walletId, String contract);

  List<CryptoWalletUnits> findAllByOrderByWalletIdAscContractAsc();
}
