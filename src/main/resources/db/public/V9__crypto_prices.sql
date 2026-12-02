-- Prices of crypto in euro, one a day, shared by every user (CryptoPrices): the assets held by someone, the id of each
-- at the price source, and the prices. New tables only.
CREATE TABLE crypto_asset (
    symbol       VARCHAR(20)  PRIMARY KEY,
    -- the id at the price source; null: not priced (the unit prices of the movements are used)
    source_id    VARCHAR(80),
    fetched_at   TIMESTAMPTZ,
    last_attempt TIMESTAMPTZ,
    last_error   VARCHAR(60)
);

CREATE TABLE crypto_price (
    symbol VARCHAR(20)    NOT NULL,
    day    DATE           NOT NULL,
    eur    DECIMAL(28, 10) NOT NULL,
    PRIMARY KEY (symbol, day)
);
