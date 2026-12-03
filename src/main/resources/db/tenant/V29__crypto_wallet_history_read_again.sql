-- The history of the watch-only wallets read before 03/12/2026 is read again from the chain: the gas of its
-- transactions was taken as hexadecimal (818 BNB instead of 2), its tokens were judged on today's market only, and the
-- assets whose transfers do not add up were not checked against the chain. The wallets stay (same ids, labels,
-- addresses); their transfers, readings and checks go, and the next run reads them again from block 0. The user's
-- choices on the tokens (whitelist, spam, hidden) stay.
DELETE FROM crypto_wallet_units;
DELETE FROM crypto_wallet_transfer;
DELETE FROM crypto_wallet_balance;
UPDATE crypto_wallet SET history_next_block = 0, history_scanned_at = NULL, history_error = NULL,
                         last_refresh_at = NULL, last_error = NULL;
