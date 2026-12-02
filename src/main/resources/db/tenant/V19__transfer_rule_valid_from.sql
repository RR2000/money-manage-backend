-- A transfer rule can count only from a day on (e.g. money moved into a pocket the bank does not share is spending
-- after the last day of that pocket imported from a statement). New nullable column: the rules there stay as they are.
ALTER TABLE transfer_rule ADD COLUMN valid_from DATE;
DROP INDEX transfer_rule_pattern;
CREATE UNIQUE INDEX transfer_rule_pattern ON transfer_rule (pattern, match_on, COALESCE(valid_from, DATE '1900-01-01'));
