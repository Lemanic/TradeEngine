#!/usr/bin/env python3
"""
Szczyty i dolki momentum z TradingView (swing_point z produ — Cipher B [BOT], MOMENTUM_WAVE na
H1/H4) zestawione z przecieciami WaveTrend (wt1/wt2, SMA 3) policzonymi na swiecach perpow
Hyperliquid. Wynik z 2026-11-28 w docs/tradingview-to-hyperliquid.md ("Momentum i FVG").

Usage:
    python3 scripts/tv_momentum_compare.py <candles_dir> <swing_point.csv>

    candles_dir     wynik scripts/hyperliquid_history_fetch.py
    swing_point.csv eksport z produ (config/data/eksport-z-produ.txt, zapytanie 2)

Biblioteka standardowa.
"""
import csv, datetime as dt, json, os, sys, collections
CANDLES, CSV = sys.argv[1], sys.argv[2]
TF = {"H1": (3600, "1h"), "H4": (14400, "4h")}
CURRENT = {"XYZ100USDC.P": "xyz:XYZ100", "GOLD": "xyz:GOLD", "ANTUSDC.P": "xyz:ANT", "005930": "xyz:SMSN",
    "SPCXUSDC.P": "xyz:SPCX", "BTCUSD": "BTC", "ETHUSD": "ETH", "TAOBUSD": "TAO", "HYPEUSD": "HYPE", "AAVEUSD": "AAVE",
    "ALGOUSD": "ALGO", "ASTER2USD": "ASTER", "BCHUSD": "BCH", "BNBUSD": "BNB", "CAKEUSD": "CAKE", "CRVUSD": "CRV",
    "DASHUSD": "DASH", "DOGEUSD": "DOGE", "FARTCOINUSD": "FARTCOIN", "FETUSD": "FET", "FLOKIUSD": "kFLOKI", "HBARUSD": "HBAR",
    "ICPUSD": "ICP", "INJUSD": "INJ", "KASUSD": "KAS", "LINKUSD": "LINK", "LITLUSD": "LIT", "LTCUSD": "LTC", "NEARUSD": "NEAR",
    "ONDOUSD": "ONDO", "PENGUPUDUSD": "PENGU", "PEPEUSD": "kPEPE", "PURRUSDC": "PURR", "RENDERUSD": "RENDER", "SKY2USD": "SKY",
    "SUIUSD": "SUI", "SUPERUSD": "SUPER", "VIRTUALUSD": "VIRTUAL", "XLMUSD": "XLM", "BONKUSD": "kBONK", "TRBUSD": "TRB"}
COINS = set(CURRENT.values())
def coin_for(t):
    if t in CURRENT:
        return CURRENT[t], ("HL" if t.endswith("USDC.P") else "SESJA" if t in ("GOLD", "005930") else "CRYPTO")
    if t.endswith("USDT.P"):
        b = t[:-6]; c = "k" + b[4:] if b.startswith("1000") else b
        if c in COINS: return c, "PERP"
    return None, None
def ema(v, n):
    a, o, p = 2/(n+1), [], None
    for x in v:
        p = x if p is None else a*x + (1-a)*p; o.append(p)
    return o
def sma(v, n):
    return [sum(v[max(0,i-n+1):i+1])/len(v[max(0,i-n+1):i+1]) for i in range(len(v))]
tv = collections.defaultdict(list); first = {}
for r in csv.DictReader(open(CSV)):
    coin, cls = coin_for(r["symbol"])
    if coin is None or r["timeframe"] not in TF: continue
    sec = TF[r["timeframe"]][0]
    t = int(dt.datetime.fromisoformat(r["detected_at_utc"].replace("Z","+00:00")).timestamp())
    d = "UP" if r["type"] == "SWING_LOW" else "DOWN"
    tv[(coin, cls, r["symbol"], r["timeframe"])].append((t//sec*sec, d))
st = collections.defaultdict(collections.Counter)
END = int(dt.datetime(2026,11,28,15,0,tzinfo=dt.timezone.utc).timestamp())
for (coin, cls, ticker, tf), ev in sorted(tv.items()):
    sec, iv = TF[tf]
    p = os.path.join(CANDLES, f"{coin.replace(':','_')}_{iv}.json")
    if not os.path.exists(p): continue
    cs = [(r["t"]//1000, float(r["h"]), float(r["l"]), float(r["c"])) for r in json.load(open(p))]
    if len(cs) < 250: continue
    ap = [(h+l+c)/3 for _, h, l, c in cs]
    esa = ema(ap, 9); d = ema([abs(a-e) for a, e in zip(ap, esa)], 9)
    ci = [(a-e)/(0.015*dd) if dd else 0 for a, e, dd in zip(ap, esa, d)]
    w1 = ema(ci, 12); w2 = sma(w1, 3)
    ours = []
    for i in range(1, len(cs)):
        if w1[i-1] <= w2[i-1] and w1[i] > w2[i]: ours.append((cs[i][0]+sec, "UP"))
        elif w1[i-1] >= w2[i-1] and w1[i] < w2[i]: ours.append((cs[i][0]+sec, "DOWN"))
    start = max(min(t for t, _ in ev) - sec, cs[200][0]); stop = max(t for t, _ in ev) + sec if cls == "PERP" else END
    ev = [e for e in ev if start <= e[0] <= stop]; ours = [o for o in ours if start <= o[0] <= stop]
    used = set(); exact = near = 0
    for t, dd in ev:
        k = next((k for k, o in enumerate(ours) if k not in used and o == (t, dd)), None)
        if k is not None: used.add(k); exact += 1; continue
        k = next((k for k, o in enumerate(ours) if k not in used and o[1] == dd and abs(o[0]-t) <= sec), None)
        if k is not None: used.add(k); near += 1
    for key in (cls, "tf:"+tf):
        s = st[key]; s["tv"] += len(ev); s["ours"] += len(ours); s["exact"] += exact; s["near"] += near
for k, s in st.items():
    m = s["exact"] + s["near"]
    print(f"{k:10} TV={s['tv']:6} nasze={s['ours']:6} zgodne={m:6} (dokladnie {s['exact']}, ±1 {s['near']})  pokrycie {100*m/s['tv']:5.1f}%  trafnosc {100*m/max(1,s['ours']):5.1f}%")
