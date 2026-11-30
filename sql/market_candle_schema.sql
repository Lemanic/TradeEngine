-- Closed candles collected from Hyperliquid (docs/tradingview-to-hyperliquid.md, "Zapis świec w bazie").
-- Prod runs ddl-auto: validate, and the entity is scanned whether or not market-data is enabled,
-- so this table has to exist BEFORE the jar that contains MarketCandleEntity starts.
--
-- One row per closed candle: native ones from the warm-up and ones built from M5 afterwards.
-- The primary key makes a repeated write an update, so restarts and gap fills never duplicate.
-- Retention (M5 30 days, M15/M30 1 year, the rest kept) is applied by the application.

CREATE TABLE market_candle
(
    symbol    VARCHAR(32)              NOT NULL,
    timeframe VARCHAR(8)               NOT NULL,
    open_time TIMESTAMP WITH TIME ZONE NOT NULL,
    open      NUMERIC(38, 18)          NOT NULL,
    high      NUMERIC(38, 18)          NOT NULL,
    low       NUMERIC(38, 18)          NOT NULL,
    close     NUMERIC(38, 18)          NOT NULL,
    volume    NUMERIC(38, 18)          NOT NULL,
    PRIMARY KEY (symbol, timeframe, open_time)
);

-- Retention deletes by timeframe and open_time across every symbol, and the primary key leads with
-- symbol, so it cannot serve that DELETE.
CREATE INDEX idx_market_candle_retention ON market_candle (timeframe, open_time);
