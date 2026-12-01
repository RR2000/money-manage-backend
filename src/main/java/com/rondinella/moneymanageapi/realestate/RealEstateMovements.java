package com.rondinella.moneymanageapi.realestate;

import com.rondinella.moneymanageapi.banktransactions.BankTransaction;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/** Read only: the outgoing bank movements of a period, for the costs of a change. */
@Hidden
public interface RealEstateMovements extends Repository<BankTransaction, Long> {
  @Query("SELECT t FROM BankTransaction t WHERE t.amount < 0 AND t.datetime >= :from AND t.datetime < :to"
      + " ORDER BY t.datetime ASC, t.id ASC")
  List<BankTransaction> outgoing(@Param("from") Timestamp from, @Param("to") Timestamp to);

  Optional<BankTransaction> findById(Long id);
}
