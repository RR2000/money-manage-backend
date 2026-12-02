-- Instalment loans with their amortisation plan (what is left is computed by day), and credits that follow a debt
-- (money lent on with the same plan: worth what is left of it). New nullable columns only: the rows there do not change.
ALTER TABLE debt ADD COLUMN principal DECIMAL(19, 2);
ALTER TABLE debt ADD COLUMN first_payment DATE;
ALTER TABLE debt ADD COLUMN payments INTEGER;
ALTER TABLE other_asset ADD COLUMN follows_debt_id BIGINT REFERENCES debt (id) ON DELETE SET NULL;
