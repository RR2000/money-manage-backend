-- FIRE (financial independence, Fire): the user's settings, one row. A new table only.
CREATE TABLE fire_settings (
    id                    BIGINT        PRIMARY KEY,
    -- for the age at the FI date
    birth_date            DATE,
    -- the yearly expenses expected in FI, in euro of today; null: the fixed costs plus the variable spending found
    expected_expenses     DECIMAL(19, 2),
    -- months of movements for the variable spending: 12 or 24
    months                INTEGER       NOT NULL DEFAULT 12,
    -- safe withdrawal rate, percent a year
    withdrawal_rate       DECIMAL(5, 2) NOT NULL DEFAULT 3.50,
    -- saved and invested every month, euro of today; null: the PAC default (1000)
    monthly_saving        DECIMAL(19, 2),
    -- yearly increase of the monthly saving, percent (real)
    saving_increase       DECIMAL(5, 2) NOT NULL DEFAULT 0,
    -- real yearly returns of the three scenarios, percent
    rate_prudent          DECIMAL(5, 2) NOT NULL DEFAULT 2.00,
    rate_base             DECIMAL(5, 2) NOT NULL DEFAULT 4.00,
    rate_optimistic       DECIMAL(5, 2) NOT NULL DEFAULT 5.50,
    include_real_estate   BOOLEAN       NOT NULL DEFAULT FALSE,
    include_other_assets  BOOLEAN       NOT NULL DEFAULT FALSE,
    include_debts         BOOLEAN       NOT NULL DEFAULT TRUE,
    -- categories and movements left out of the variable spending (investments, one-offs): ids, comma separated
    excluded_categories   VARCHAR(2000) NOT NULL DEFAULT '',
    excluded_movements    VARCHAR(4000) NOT NULL DEFAULT '',
    -- expected state pension (INPS), euro a month of today, and from which age; null: none
    pension_monthly       DECIMAL(19, 2),
    pension_age           INTEGER
);
