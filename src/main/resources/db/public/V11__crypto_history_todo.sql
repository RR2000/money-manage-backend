-- The assets whose past prices are still to be read (CryptoHistory): written before the reading starts, removed when an
-- asset is done, so a restart goes on from what is left. New table only.
CREATE TABLE crypto_history_todo (
    symbol     VARCHAR(20) PRIMARY KEY,
    from_day   DATE        NOT NULL,
    attempts   INT         NOT NULL DEFAULT 0,
    last_error VARCHAR(120)
);
