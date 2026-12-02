-- Cadences of two and four years (BIENNIAL, QUADRENNIAL): the name does not fit in 10 characters. Wider column only.
ALTER TABLE category_rule ALTER COLUMN cadence TYPE VARCHAR(12);
