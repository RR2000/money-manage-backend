package com.rondinella.moneymanageapi.banktransactions;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountReminderRepository extends JpaRepository<AccountReminder, String> {
}
