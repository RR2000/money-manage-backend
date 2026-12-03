package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CryptoWalletTokenRepository extends JpaRepository<CryptoWalletToken, CryptoWalletToken.Key> {

  List<CryptoWalletToken> findAllByOrderBySymbolAsc();
}
