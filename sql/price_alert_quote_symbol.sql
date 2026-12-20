-- SAFE migration for ratio alerts (/alert tao/btc 0.0035, 2026-12): price_alert gets the second market of the pair.
-- Rows already there are plain price alerts and keep NULL. Adds the column ONLY IF IT IS MISSING; drops, deletes and
-- changes nothing else, and running it twice is harmless.
--
--   psql -h localhost -U <user> -d postgres -v ON_ERROR_STOP=1 -f sql/price_alert_quote_symbol.sql
--
-- Run it BEFORE the jar that carries the column: prod runs ddl-auto: validate, so without it the new jar refuses to
-- start (and the old one can simply be started again). The old jar runs fine with the extra column, but it would read
-- an active ratio alert as a price alert on the first market: cancel ratio alerts (/del) before going back to it.

ALTER TABLE price_alert
    ADD COLUMN IF NOT EXISTS quote_symbol VARCHAR(64);

SELECT column_name, data_type, is_nullable
FROM information_schema.columns
WHERE table_schema = current_schema()
  AND table_name = 'price_alert'
ORDER BY ordinal_position;
