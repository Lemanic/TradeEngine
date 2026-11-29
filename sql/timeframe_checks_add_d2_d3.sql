-- Adds D2 and D3 to the timeframe CHECK constraints that Hibernate created on the original tables.
-- Needed before the first D2/D3 write into them — at the latest before switching
-- market-data.signals.divergences to HL (then D2/D3 divergences go into divergence_signal).
-- ddl-auto: validate does not look at CHECK constraints, so a missing value only shows up as a
-- failed INSERT at runtime. Found on prod 2026-11-29: all four tables listed M1..W1 only.
--
-- Safe to run while the app is up: one short transaction, existing rows are re-checked (all pass).
-- Run it again whenever a value is added to the Timeframe enum, with the new value in the list.

BEGIN;

ALTER TABLE divergence_signal DROP CONSTRAINT IF EXISTS divergence_signal_timeframe_check;
ALTER TABLE divergence_signal ADD CONSTRAINT divergence_signal_timeframe_check
    CHECK (timeframe IN ('M1', 'M3', 'M5', 'M15', 'M30', 'H1', 'H2', 'H4', 'H8', 'H12', 'D1', 'D2', 'D3', 'W1'));

ALTER TABLE fvg_zone DROP CONSTRAINT IF EXISTS fvg_zone_timeframe_check;
ALTER TABLE fvg_zone ADD CONSTRAINT fvg_zone_timeframe_check
    CHECK (timeframe IN ('M1', 'M3', 'M5', 'M15', 'M30', 'H1', 'H2', 'H4', 'H8', 'H12', 'D1', 'D2', 'D3', 'W1'));

ALTER TABLE market_bias DROP CONSTRAINT IF EXISTS market_bias_timeframe_check;
ALTER TABLE market_bias ADD CONSTRAINT market_bias_timeframe_check
    CHECK (timeframe IN ('M1', 'M3', 'M5', 'M15', 'M30', 'H1', 'H2', 'H4', 'H8', 'H12', 'D1', 'D2', 'D3', 'W1'));

ALTER TABLE swing_point DROP CONSTRAINT IF EXISTS swing_point_timeframe_check;
ALTER TABLE swing_point ADD CONSTRAINT swing_point_timeframe_check
    CHECK (timeframe IN ('M1', 'M3', 'M5', 'M15', 'M30', 'H1', 'H2', 'H4', 'H8', 'H12', 'D1', 'D2', 'D3', 'W1'));

COMMIT;

-- Check: four rows, each definition now containing 'D2' and 'D3'.
SELECT conrelid::regclass AS tabela, conname AS ograniczenie,
       pg_get_constraintdef(oid) LIKE '%''D2''%' AND pg_get_constraintdef(oid) LIKE '%''D3''%' AS ma_d2_d3
FROM pg_constraint
WHERE contype = 'c' AND conname LIKE '%timeframe_check';
