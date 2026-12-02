-- The OMI quotes of a property read by money itself from the Agenzia delle Entrate public consultation, semester by
-- semester. The property says where it is for OMI (province, zone, band) and which row of the quotes is its own
-- (type and condition); the switch turns the reading on. Nothing already there changes: the quotes there are the
-- user's (MANUAL), and a quote of the user is never overwritten by one read from the site (OMI_AUTO).
ALTER TABLE real_estate
    -- the province of the municipality, e.g. TO (the municipality is municipality_code)
    ADD COLUMN omi_province   VARCHAR(2),
    -- the OMI zone, e.g. C2, and its band ("fascia") as the site writes it, e.g. Semicentrale/...
    ADD COLUMN omi_zone       VARCHAR(10),
    ADD COLUMN omi_band       VARCHAR(200),
    -- the row of the quotes: the type (e.g. Abitazioni di tipo economico) and the condition (NORMALE, OTTIMO, SCADENTE)
    ADD COLUMN omi_type       VARCHAR(60),
    ADD COLUMN omi_condition  VARCHAR(10),
    ADD COLUMN omi_auto       BOOLEAN NOT NULL DEFAULT FALSE,
    -- the last reading: when, and how it went (OK, or a code: UNREACHABLE, NO_ZONE, NO_ROW, BAD_PAGE...)
    ADD COLUMN omi_checked_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN omi_status     VARCHAR(30);

ALTER TABLE real_estate_omi_quote
    -- MANUAL (typed in by the user) or OMI_AUTO (read from the site)
    ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT 'MANUAL';
