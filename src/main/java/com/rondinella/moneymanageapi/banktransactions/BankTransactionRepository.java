package com.rondinella.moneymanageapi.banktransactions;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;

@Hidden
public interface BankTransactionRepository extends JpaRepository<BankTransaction, Long> {
  @Query("SELECT DISTINCT t.account FROM BankTransaction t")
  List<String> findDistinctAccounts();

  // movements of the same moment: by id, the order they were added (the balances are rebuilt in this order)
  List<BankTransaction> findTransactionByAccountOrderByDatetimeAscIdAsc(String account);

  List<BankTransaction> findTransactionByAccountOrderByDatetimeDescIdDesc(String account);

  BankTransaction findFirstByAccountAndDatetimeLessThanEqualOrderByDatetimeDescIdDesc(String account, Timestamp day);

  BankTransaction findFirstByAccountOrderByDatetimeDescIdDesc(String account);

  List<BankTransaction> findByAccountAndDatetimeBetweenOrderByIdAsc(String account, Timestamp from, Timestamp to);

  /** the credits of every account in a time range (salary: the bank credit of a pay day) */
  List<BankTransaction> findByDatetimeBetweenAndAmountGreaterThanOrderByDatetimeAscIdAsc(Timestamp from, Timestamp to,
                                                                                         java.math.BigDecimal above);

  /** Rows without a bank id in a period: the ones a movement from the bank can be matched to. */
  List<BankTransaction> findByAccountAndExternalRefIsNullAndDatetimeBetweenOrderByIdAsc(String account, Timestamp from,
                                                                                        Timestamp to);

  @Query("SELECT t.externalRef FROM BankTransaction t WHERE t.account = :account AND t.externalRef IS NOT NULL")
  List<String> findExternalRefs(String account);

  /** The oldest movement of the account that the bank knows (a row of the bank, or a row matched to one). */
  @Query("SELECT min(t.datetime) FROM BankTransaction t WHERE t.account = :account AND t.externalRef IS NOT NULL")
  Timestamp findBankFrom(String account);

  @Query("SELECT min(t.datetime) FROM BankTransaction t WHERE t.account = :account")
  Timestamp findFirstDatetime(String account);

  /** Rows from a file or typed in that no movement of the bank was matched to. */
  List<BankTransaction> findByAccountAndExternalRefIsNullAndSourceNotOrderByDatetimeAscIdAsc(String account,
                                                                                            BankTransaction.Source source);

  /** Rows of every account by source: how many, first and last moment. */
  @Query("SELECT t.account, t.source, count(t), min(t.datetime), max(t.datetime) FROM BankTransaction t "
      + "GROUP BY t.account, t.source")
  List<Object[]> countByAccountAndSource();

  /** currencies of every account, the most used first */
  @Query("SELECT t.account, t.currency, count(t) FROM BankTransaction t WHERE t.currency IS NOT NULL "
      + "GROUP BY t.account, t.currency ORDER BY count(t) DESC")
  List<Object[]> countByAccountAndCurrency();

  @Transactional
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("DELETE FROM BankTransaction t WHERE t.account = :account")
  int deleteAllOfAccount(String account);

  @Query("""
      SELECT DATE(bt.datetime) AS day, SUM(bt.amount)
      FROM BankTransaction bt
      WHERE bt.account = :account
      AND bt.amount > 0
      AND bt.datetime BETWEEN :startTimestamp AND :endTimestamp
      GROUP BY DATE(bt.datetime)
      ORDER BY DATE(bt.datetime)""")
  List<Object[]> findDailyDepositSumByAccountAndDateRange(String account, Timestamp startTimestamp, Timestamp endTimestamp);
}
