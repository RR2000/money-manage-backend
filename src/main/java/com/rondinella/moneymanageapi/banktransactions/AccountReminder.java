package com.rondinella.moneymanageapi.banktransactions;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** The user's choice on the reminder of one account (see {@link AccountReminders}). */
@Getter
@Setter
@Entity
@Table(name = "account_reminder")
public class AccountReminder {
  @Id
  String account;
  boolean enabled;
  int days;
}
