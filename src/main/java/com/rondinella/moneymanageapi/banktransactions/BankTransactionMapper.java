package com.rondinella.moneymanageapi.banktransactions;

import org.mapstruct.Mapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Mapper
public interface BankTransactionMapper {
  BankTransactionMapper INSTANCE = new BankTransactionMapperImpl(); // Singleton instance

  /** the columns of a Unicredit export (a CSV with ";") */
  /** the account of every movement of a Unicredit export */
  String UNICREDIT_ACCOUNT = "Unicredit";
  String UNICREDIT_DATE = "Data Registrazione";
  String UNICREDIT_DESCRIPTION = "Descrizione";
  String UNICREDIT_AMOUNT = "Importo (EUR)";
  java.util.List<String> UNICREDIT_COLUMNS = java.util.List.of(UNICREDIT_DATE, UNICREDIT_DESCRIPTION, UNICREDIT_AMOUNT);

  BankTransactionDto toDto(BankTransaction entity);

  BankTransaction toEntity(BankTransactionDto entity);

  List<BankTransactionDto> toDto(List<BankTransaction> entity);

  List<BankTransaction> toEntity(List<BankTransactionDto> entity);

  default BankTransactionDto toDtoFromUnicredit(Map<String, Object> rowData) {
    if (rowData == null) {
      return null;
    }
    BankTransactionDto dto = new BankTransactionDto();
    dto.setAccount(UNICREDIT_ACCOUNT);
    dto.setDatetime(Timestamp.valueOf((String) rowData.get(UNICREDIT_DATE)));
    dto.setDescription((String) rowData.get(UNICREDIT_DESCRIPTION));
    dto.setAmount(new BigDecimal((String) rowData.get(UNICREDIT_AMOUNT)));
    dto.setFee(BigDecimal.ZERO);
    dto.setCurrency("EUR");
    return dto;
  }

  default BankTransactionDto toDtoFromRevolut(Map<String, Object> rowData) {
    if (rowData == null) {
      return null;
    }
    BankTransactionDto dto = new BankTransactionDto();
    dto.setAccount("Revolut_" + rowData.get("Product"));
    dto.setDatetime(Timestamp.valueOf((String) rowData.get("Started Date")));
    dto.setDescription((String) rowData.get("Description"));
    dto.setAmount(new BigDecimal((String) rowData.get("Amount")));
    dto.setFee(new BigDecimal((String) rowData.get("Fee")));
    dto.setCurrency((String) rowData.get("Currency"));
    return dto;
  }

}
