-- READ-ONLY check before deploying a jar: which tables the application needs, and which are missing.
-- Changes nothing (only SELECTs). Run on the prod machine:
--
--   psql -h localhost -U <user> -d postgres -f sql/check_prod_tables.sql
--
-- The prod profile runs ddl-auto: validate, so every table below must exist before the jar starts;
-- a missing one stops the start (the old jar can simply be started again).

SELECT t.table_name,
       CASE WHEN i.table_name IS NULL THEN '*** BRAK ***' ELSE 'jest' END AS status,
       t.created_by
FROM (VALUES ('accumulation_dry_run_trade', 'sql/accumulation_dry_run_trade_schema.sql'),
             ('price_alert', 'sql/price_alert_schema.sql'),
             ('alert_mute', 'sql/alert_mute_schema.sql'),
             ('market_candle', 'sql/market_candle_schema.sql'),
             ('shadow_divergence', 'sql/shadow_divergence_schema.sql'),
             ('portfolio_snapshot', 'sql/portfolio_schema.sql'),
             ('portfolio_position', 'sql/portfolio_schema.sql'),
             ('manual_holding', 'sql/portfolio_schema.sql'),
             ('hyperliquid_fill', 'sql/portfolio_schema.sql'),
             ('portfolio_deposit', 'sql/portfolio_deposit_schema.sql'),
             ('divergence_signal', 'Hibernate (najstarsze)'),
             ('fvg_zone', 'Hibernate (najstarsze)'),
             ('market_bias', 'Hibernate (najstarsze)'),
             ('swing_point', 'Hibernate (najstarsze)')) AS t(table_name, created_by)
LEFT JOIN information_schema.tables i
       ON i.table_name = t.table_name AND i.table_schema = current_schema()
ORDER BY (i.table_name IS NULL) DESC, t.table_name;

-- The two tables of this deploy: their columns, if they exist (empty result = table missing).
SELECT table_name, column_name, data_type
FROM information_schema.columns
WHERE table_schema = current_schema()
  AND table_name IN ('accumulation_dry_run_trade', 'price_alert')
ORDER BY table_name, ordinal_position;
