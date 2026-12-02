-- A debt can say when the money arrived (before its first instalment); a credit can follow the movements of the
-- money given and repaid. New nullable columns only.
ALTER TABLE debt ADD COLUMN disbursed_on DATE;
ALTER TABLE other_asset ADD COLUMN given_text VARCHAR(500);
ALTER TABLE other_asset ADD COLUMN repaid_text VARCHAR(500);
