-- Real Italian inflation, shared by every user (Inflation): the monthly consumer price index of an official open series
-- and where it comes from. New tables only.
CREATE TABLE price_index (
    series VARCHAR(60)    NOT NULL,
    -- the first day of the month
    month  DATE           NOT NULL,
    value  DECIMAL(12, 4) NOT NULL,
    PRIMARY KEY (series, month)
);

CREATE TABLE price_index_series (
    series         VARCHAR(60)  PRIMARY KEY,
    -- e.g. "Eurostat HICP (prc_hicp_minr), Italy, all items, 2015=100"
    source         VARCHAR(200) NOT NULL,
    -- when the source says it last changed the data, and when they were read here
    source_updated TIMESTAMPTZ,
    fetched_at     TIMESTAMPTZ,
    -- the last attempt and, if it failed, a short code (UNREACHABLE, HTTP_503, BAD_DATA); the data stay as they were
    last_attempt   TIMESTAMPTZ,
    last_error     VARCHAR(60)
);
