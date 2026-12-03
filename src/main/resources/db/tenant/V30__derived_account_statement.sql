-- A derived savings account whose own statement was imported: from the statement's first day its rows are the
-- statement's and the estimate (mirrors of the source's transfers, opening, corrections, estimated interest) stops.
-- New columns only.
ALTER TABLE derived_account ADD COLUMN statement_from DATE;
ALTER TABLE derived_account ADD COLUMN statement_opening DECIMAL(19, 2);
