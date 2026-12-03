package com.rondinella.moneymanageapi.crypto;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CryptoAddressRepository extends JpaRepository<CryptoAddress, String> {
}
