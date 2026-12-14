-- SAFE migration for the second dry run (H8/H12 > M10 > M5, 2026-12): the history table gets a column saying which
-- dry run wrote a row. Rows already there are the first dry run's and get 'H4'. Adds the column ONLY IF IT IS MISSING;
-- drops, deletes and changes nothing else, and running it twice is harmless.
--
--   psql -h localhost -U <user> -d postgres -v ON_ERROR_STOP=1 -f sql/accumulation_dry_run_trade_variant.sql
--
-- Run it BEFORE the jar that carries the column: prod runs ddl-auto: validate, so without it the new jar refuses to
-- start (and the old one can simply be started again). The old jar does not mind the extra column — it never writes it,
-- and the default fills it in.

BEGIN;

ALTER TABLE accumulation_dry_run_trade
    ADD COLUMN IF NOT EXISTS variant VARCHAR(16) NOT NULL DEFAULT 'H4';

COMMIT;

SELECT variant, COUNT(*) AS rows
FROM accumulation_dry_run_trade
GROUP BY variant
ORDER BY variant;
