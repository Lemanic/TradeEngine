#!/usr/bin/env python3
"""
Checks that every market planned for the TradingView -> Hyperliquid migration still trades on
Hyperliquid, with its 24h volume, and that the dropped ones are still missing.

Usage:
    python3 scripts/hyperliquid_markets.py [--quality]

    --quality  also fetch one week of 5m candles per market and report missing candles, flat
               candles (high == low) and candles with at most two trades. One candleSnapshot
               request per market, ~50 weight each: 40 markets stay well under the
               1200/min/IP limit, but do not run it in a loop next to the production app.

Background and decisions: docs/tradingview-to-hyperliquid.md.

Standard library only, public API, no key. A python.org build on macOS ships without CA
certificates and fails with CERTIFICATE_VERIFY_FAILED; point it at the system bundle:
    SSL_CERT_FILE=/etc/ssl/cert.pem python3 scripts/hyperliquid_markets.py
"""
import json
import sys
import time
import urllib.request

INFO_URL = "https://api.hyperliquid.xyz/info"

# Watchlist name -> Hyperliquid coin. HIP-3 markets carry the deployer's prefix ("xyz:"),
# the k-prefixed perps are quoted per 1000 tokens.
MARKETS = {
    "nasdaq": "xyz:XYZ100", "gold": "xyz:GOLD", "ant": "xyz:ANT", "spcx": "xyz:SPCX",
    "samsung": "xyz:SMSN",
    "btc": "BTC", "tao": "TAO", "eth": "ETH", "aave": "AAVE", "algo": "ALGO", "aster": "ASTER", "bch": "BCH",
    "bnb": "BNB", "bonk": "kBONK", "cake": "CAKE", "crv": "CRV", "dash": "DASH", "doge": "DOGE",
    "fartcoin": "FARTCOIN", "fet": "FET", "floki": "kFLOKI", "hbar": "HBAR", "hype": "HYPE",
    "icp": "ICP", "inj": "INJ", "kas": "KAS", "link": "LINK", "lit": "LIT", "ltc": "LTC",
    "near": "NEAR", "ondo": "ONDO", "pengu": "PENGU", "pepe": "kPEPE", "purr": "PURR",
    "render": "RENDER", "sky": "SKY", "sui": "SUI", "super": "SUPER", "trb": "TRB",
    "virtual": "VIRTUAL", "xlm": "XLM",
}

# Dropped on 2026-11-28 because Hyperliquid had no such perp. xyz:QNT exists, but it is not
# Quant (33.9 USD on Hyperliquid against 141 USD on CoinMarketCap), so it counts as missing.
DROPPED = ["QNT", "THETA", "NEXO", "TEL", "ORCA"]


def post(body):
    request = urllib.request.Request(INFO_URL, data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def perp_markets():
    """Every perp on the main dex and on every HIP-3 dex: name -> (24h volume, delisted)."""
    dexes = [None] + [d["name"] for d in post({"type": "perpDexs"}) if d]
    markets = {}
    for dex in dexes:
        body = {"type": "metaAndAssetCtxs"} if dex is None else {"type": "metaAndAssetCtxs", "dex": dex}
        meta, ctxs = post(body)
        # Perp universe and ctxs are positionally aligned (unlike spot, see CLAUDE.md).
        for asset, ctx in zip(meta["universe"], ctxs):
            markets[asset["name"]] = (float(ctx.get("dayNtlVlm") or 0), bool(asset.get("isDelisted")))
    return markets


def candle_quality(coin):
    now = int(time.time() * 1000)
    week = 7 * 24 * 3600 * 1000
    candles = post({"type": "candleSnapshot",
                    "req": {"coin": coin, "interval": "5m", "startTime": now - week, "endTime": now}})
    expected = week // (5 * 60 * 1000)
    flat = sum(1 for c in candles if c["h"] == c["l"])
    thin = sum(1 for c in candles if c["n"] <= 2)
    # The last candle is still open, so a complete week returns expected + 1.
    missing = max(0, expected - (len(candles) - 1))
    return f"missing={missing} flat={100 * flat / len(candles):.0f}% <=2 trades={100 * thin / len(candles):.0f}%"


def main():
    quality = "--quality" in sys.argv[1:]
    markets = perp_markets()

    available = 0
    for name, coin in MARKETS.items():
        volume, delisted = markets.get(coin, (0.0, True))
        status = "OK" if coin in markets and not delisted else "MISSING"
        available += status == "OK"
        line = f"{status:7} {name:9} {coin:12} vol24h=${volume:>15,.0f}"
        if quality and status == "OK":
            line += "  " + candle_quality(coin)
        print(line)

    print(f"\n{available}/{len(MARKETS)} planned markets trade on Hyperliquid")

    bare = {name.split(":")[-1].upper(): name for name, (_, delisted) in markets.items() if not delisted}
    for symbol in DROPPED:
        found = bare.get(symbol) or bare.get("K" + symbol)
        print(f"dropped {symbol:6} {'now listed as ' + found + ' - check whether it is the same asset' if found else 'still missing'}")


if __name__ == "__main__":
    main()
