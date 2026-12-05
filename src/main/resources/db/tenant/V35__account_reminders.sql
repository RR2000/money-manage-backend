-- The reminder to import a new statement into an account fed by files: the user's choice for one account, on or off,
-- and after how many days without movements. No row: the app's default (on for an account with movements in the last
-- year, after 30 days). A new table only: nothing that is there changes.
CREATE TABLE account_reminder (
    account VARCHAR(200) PRIMARY KEY,
    enabled BOOLEAN      NOT NULL,
    days    INTEGER      NOT NULL DEFAULT 30
);
