-- Crypto taxes by kind of operation (CryptoFiscal, Taxes).

-- The time of a trade, so the legs of one trade (sold, bought) are told apart from the other trades of the day (Binance
-- files have it; Revolut statements only have the day: empty). A file imported again fills it on the rows already
-- there. The rest of the table does not change.
ALTER TABLE crypto_movement ADD COLUMN traded_at TIMESTAMP;

-- Which crypto disposals the user counts as taxable, beyond the law's sure cases (to euro: always; between crypto with
-- the same characteristics: never): crypto to e-money tokens (USDC, EURC...) and to the other stablecoins (USDT,
-- BUSD...). One row at most; no row: the Agenzia delle Entrate's reading (both taxable). New table.
CREATE TABLE crypto_tax_rule (
    id                     SMALLINT PRIMARY KEY CHECK (id = 1),
    crypto_to_emt          BOOLEAN     NOT NULL,
    crypto_to_other_stable BOOLEAN     NOT NULL,
    updated_at             TIMESTAMPTZ NOT NULL
);
