package com.rondinella.moneymanageapi.banktransactions;

/**
 * The balances of a money account were rebuilt ({@link BankTransactionService#computeCumulativeAmount}): its movements
 * may have changed (import, bank sync, deletion). Published in the same transaction, so listeners (the derived savings
 * accounts that read this account's transfers) work on the same data.
 */
public record AccountBalancesChanged(String account) {
}
