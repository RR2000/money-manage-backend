-- A fixed cost can be an estimate: a yearly amount given by hand (e.g. the average of two years of instalments that do
-- not come every month). New nullable column: nothing changes for the categories already there.
ALTER TABLE category ADD COLUMN estimated_yearly NUMERIC(14, 2);
