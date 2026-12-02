-- The euro reference rates of the ECB (units of a currency for one euro) by day, shared by every user.
CREATE TABLE IF NOT EXISTS fx_rate (
    currency VARCHAR(3)     NOT NULL,
    day      DATE           NOT NULL,
    per_eur  DECIMAL(20, 8) NOT NULL,
    PRIMARY KEY (currency, day)
);
