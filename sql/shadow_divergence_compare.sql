-- Stage 3: divergences computed from Hyperliquid candles (shadow_divergence) next to the ones that
-- came from TradingView webhooks (divergence_signal). docs/tradingview-to-hyperliquid.md.
--
-- Run on prod (psql or DBeaver). Covers the time since the first shadow divergence, only the
-- markets that are collected (market_candle) and only H1–D1 — TradingView has had no divergence
-- alerts on M15/M30 and has none on D2/D3/W1, so those would all read as "HL only".
-- A TradingView alert is matched to the candle it closed (~20 s after the close) and may sit one
-- candle away: different data (CRYPTO: index vs Hyperliquid perps) can shift a pivot by one bar.
--
-- Expected from the 2026-11-28 back-test: ~92% of TradingView alerts matched on CRYPTO: and
-- exchange-perp charts, 100% on charts that are Hyperliquid on TradingView too
-- (XYZ100USDC.P, ANTUSDC.P, SPCXUSDC.P). GOLD and 005930 are different instruments — ignore them.


-- 1) Summary per timeframe
WITH tf(timeframe, sec) AS (VALUES ('H1', 3600), ('H2', 7200), ('H4', 14400), ('H8', 28800),
                                   ('H12', 43200), ('D1', 86400)),
     since AS (SELECT min(candle_close_time) AS t FROM shadow_divergence),
     collected AS (SELECT DISTINCT symbol FROM market_candle),
     tv AS (SELECT d.id, d.symbol, d.timeframe, d.direction, tf.sec,
                   to_timestamp(floor(extract(epoch FROM d.detected_at) / tf.sec) * tf.sec) AS bar_close
            FROM divergence_signal d
            JOIN tf ON tf.timeframe = d.timeframe
            WHERE d.detected_at > (SELECT t FROM since)
              AND d.symbol IN (SELECT symbol FROM collected)),
     hl AS (SELECT s.id, s.symbol, s.timeframe, s.direction, tf.sec, s.candle_close_time AS bar_close
            FROM shadow_divergence s
            JOIN tf ON tf.timeframe = s.timeframe),
     pairs AS (SELECT coalesce(tv.timeframe, hl.timeframe) AS timeframe,
                      CASE WHEN tv.id IS NULL THEN 'TYLKO_HL'
                           WHEN hl.id IS NULL THEN 'TYLKO_TV'
                           WHEN tv.bar_close = hl.bar_close THEN 'ZGODNE'
                           ELSE 'ZGODNE_1_SWIECA' END AS result
               FROM tv
               FULL JOIN hl ON hl.symbol = tv.symbol AND hl.timeframe = tv.timeframe
                   AND hl.direction = tv.direction
                   AND abs(extract(epoch FROM hl.bar_close - tv.bar_close)) <= tv.sec)
SELECT timeframe,
       count(*) FILTER (WHERE result IN ('ZGODNE', 'ZGODNE_1_SWIECA')) AS zgodne,
       count(*) FILTER (WHERE result = 'ZGODNE')                     AS na_tej_samej_swiecy,
       count(*) FILTER (WHERE result = 'TYLKO_TV')                   AS tylko_tv,
       count(*) FILTER (WHERE result = 'TYLKO_HL')                   AS tylko_hl
FROM pairs
GROUP BY timeframe
ORDER BY min((SELECT sec FROM tf WHERE tf.timeframe = pairs.timeframe));


-- 2) Every divergence, side by side — the mismatches are the rows to look at on the chart
WITH tf(timeframe, sec) AS (VALUES ('H1', 3600), ('H2', 7200), ('H4', 14400), ('H8', 28800),
                                   ('H12', 43200), ('D1', 86400)),
     since AS (SELECT min(candle_close_time) AS t FROM shadow_divergence),
     collected AS (SELECT DISTINCT symbol FROM market_candle),
     tv AS (SELECT d.id, d.symbol, d.timeframe, d.direction, tf.sec,
                   to_timestamp(floor(extract(epoch FROM d.detected_at) / tf.sec) * tf.sec) AS bar_close
            FROM divergence_signal d
            JOIN tf ON tf.timeframe = d.timeframe
            WHERE d.detected_at > (SELECT t FROM since)
              AND d.symbol IN (SELECT symbol FROM collected)),
     hl AS (SELECT s.*, tf.sec, s.candle_close_time AS bar_close
            FROM shadow_divergence s
            JOIN tf ON tf.timeframe = s.timeframe)
SELECT coalesce(tv.symbol, hl.symbol)       AS symbol,
       coalesce(tv.timeframe, hl.timeframe) AS timeframe,
       coalesce(tv.direction, hl.direction) AS direction,
       tv.bar_close                         AS tv_candle_close,
       hl.bar_close                         AS hl_candle_close,
       CASE WHEN tv.id IS NULL THEN 'TYLKO_HL'
            WHEN hl.id IS NULL THEN 'TYLKO_TV'
            WHEN tv.bar_close = hl.bar_close THEN 'ZGODNE'
            ELSE 'ZGODNE_1_SWIECA' END      AS result,
       round(hl.osc_pivot::numeric, 1)      AS hl_wt1_pivot,
       round(hl.osc_previous::numeric, 1)   AS hl_wt1_previous
FROM tv
FULL JOIN hl ON hl.symbol = tv.symbol AND hl.timeframe = tv.timeframe AND hl.direction = tv.direction
    AND abs(extract(epoch FROM hl.bar_close - tv.bar_close)) <= tv.sec
ORDER BY 1, 2, coalesce(tv.bar_close, hl.bar_close);
