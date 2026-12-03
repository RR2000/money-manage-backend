-- What an address the wallets traded with is, read once from the chain (eth_getCode, then name, symbol, token0,
-- token1, factory of the contract): a contract or a plain wallet, and what kind of contract. A cache: new table only.
CREATE TABLE crypto_address (
    address    VARCHAR(42) PRIMARY KEY,
    contract   BOOLEAN NOT NULL,
    kind       VARCHAR(16) NOT NULL,
    name       VARCHAR(100),
    symbol     VARCHAR(40),
    token0     VARCHAR(42),
    token1     VARCHAR(42),
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL
);
