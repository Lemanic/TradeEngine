#!/usr/bin/env python3
"""
Porownanie historycznych alertow dywergencji z TradingView (divergence_signal z produ) z
dywergencjami policzonymi na swiecach perpow Hyperliquid trzema algorytmami: Wavetrend in Dynamic
Zones (wt1, piwoty 5/1, bez progow) oraz Cipher B (wt2, fraktale, jeden albo oba zakresy).
Wynik z 2026-11-28: docs/tradingview-to-hyperliquid.md, "Porownanie z historycznymi alertami".

Usage:
    python3 scripts/tv_divergence_compare.py <candles_dir> <divergence_signal.csv> [--detail]

    candles_dir           wynik scripts/hyperliquid_history_fetch.py
    divergence_signal.csv eksport z produ, zapytanie w config/data/eksport-z-produ.txt
                          (kolumny id, symbol, timeframe, direction, detected_at_utc)
    --detail              rozbieznosci dla wykresow TV z Hyperliquid (te same dane)

Dopasowanie: ten sam rynek, interwal i kierunek, swieca potwierdzenia ta sama albo sasiednia.
Okno: od pierwszego alertu TV na danym interwale (alerty zakladano osobno dla kazdego).
Biblioteka standardowa.
"""
import csv, datetime as dt, json, math, os, sys, collections

CANDLES, CSV = sys.argv[1], sys.argv[2]
DETAIL = "--detail" in sys.argv
H = 3600
TF_SEC = {"H1": H, "H2": 2*H, "H4": 4*H, "H8": 8*H, "H12": 12*H, "D1": 24*H}
TFS = list(TF_SEC)
WARMUP = 200

CURRENT = {  # ticker TV (obecna era) -> coin HL
    "XYZ100USDC.P": "xyz:XYZ100", "GOLD": "xyz:GOLD", "ANTUSDC.P": "xyz:ANT", "005930": "xyz:SMSN",
    "SPCXUSDC.P": "xyz:SPCX", "BTCUSD": "BTC", "ETHUSD": "ETH", "TAOBUSD": "TAO", "HYPEUSD": "HYPE",
    "AAVEUSD": "AAVE", "ALGOUSD": "ALGO", "ASTER2USD": "ASTER", "BCHUSD": "BCH", "BNBUSD": "BNB",
    "CAKEUSD": "CAKE", "CRVUSD": "CRV", "DASHUSD": "DASH", "DOGEUSD": "DOGE", "FARTCOINUSD": "FARTCOIN",
    "FETUSD": "FET", "FLOKIUSD": "kFLOKI", "HBARUSD": "HBAR", "ICPUSD": "ICP", "INJUSD": "INJ",
    "KASUSD": "KAS", "LINKUSD": "LINK", "LITLUSD": "LIT", "LTCUSD": "LTC", "NEARUSD": "NEAR",
    "ONDOUSD": "ONDO", "PENGUPUDUSD": "PENGU", "PEPEUSD": "kPEPE", "PURRUSDC": "PURR",
    "RENDERUSD": "RENDER", "SKY2USD": "SKY", "SUIUSD": "SUI", "SUPERUSD": "SUPER",
    "VIRTUALUSD": "VIRTUAL", "XLMUSD": "XLM", "BONKUSD": "kBONK", "TRBUSD": "TRB"}
COINS = set(CURRENT.values())


def coin_for(ticker):
    if ticker in CURRENT:
        return CURRENT[ticker], ("HL" if ticker.endswith("USDC.P") else
                                 "SESJA" if ticker in ("GOLD", "005930") else "CRYPTO")
    if ticker.endswith("USDT.P"):  # stara era: perpy Bybit/Binance
        base = ticker[:-6]
        coin = "k" + base[4:] if base.startswith("1000") else base
        if coin in COINS:
            return coin, "PERP"
    return None, None


def load(coin, interval):
    path = os.path.join(CANDLES, f"{coin.replace(':', '_')}_{interval}.json")
    rows = json.load(open(path))
    return [(r["t"] // 1000, float(r["o"]), float(r["h"]), float(r["l"]), float(r["c"])) for r in rows]


def aggregate(candles, src_sec, dst_sec):
    out, bucket, start = [], [], None
    for c in candles:
        b = c[0] // dst_sec * dst_sec
        if start is not None and b != start:
            if len(bucket) == dst_sec // src_sec:
                out.append((start, bucket[0][1], max(x[2] for x in bucket), min(x[3] for x in bucket), bucket[-1][4]))
            bucket = []
        start = b
        bucket.append(c)
    if bucket and len(bucket) == dst_sec // src_sec:
        out.append((start, bucket[0][1], max(x[2] for x in bucket), min(x[3] for x in bucket), bucket[-1][4]))
    return out


def series(coin, tf):
    if tf == "H1":
        return load(coin, "1h")
    if tf == "H2":
        return aggregate(load(coin, "1h"), H, 2*H)
    if tf == "H4":
        return load(coin, "4h")
    if tf in ("H8", "H12"):
        return aggregate(load(coin, "4h"), 4*H, TF_SEC[tf])
    return load(coin, "1d")


def ema(values, n):
    a, out, prev = 2 / (n + 1), [], None
    for v in values:
        prev = v if prev is None else a * v + (1 - a) * prev
        out.append(prev)
    return out


def sma(values, n):
    out = []
    for i in range(len(values)):
        w = values[max(0, i - n + 1): i + 1]
        out.append(sum(w) / len(w))
    return out


def wavetrend(candles):
    ap = [(c[2] + c[3] + c[4]) / 3 for c in candles]
    esa = ema(ap, 9)
    d = ema([abs(a - e) for a, e in zip(ap, esa)], 9)
    ci = [(a - e) / (0.015 * dd) if dd else 0.0 for a, e, dd in zip(ap, esa, d)]
    wt1 = ema(ci, 12)
    return wt1, sma(wt1, 3)


def dz_divergences(candles, wt1, lbl=5, lbr=1, lo=2, hi=100):
    """ta.pivotlow/high(osc, 5, 1) na wt1, regularne, bez progow. Sygnal na swiecy i (piwot i-1)."""
    out, last_pl, last_ph = [], None, None
    for i in range(lbl + lbr, len(candles)):
        p = i - lbr
        left, right = wt1[p - lbl:p], wt1[p + 1:i + 1]
        pl = all(wt1[p] < x for x in left) and all(wt1[p] < x for x in right)
        ph = all(wt1[p] > x for x in left) and all(wt1[p] > x for x in right)
        if pl:
            if last_pl is not None and lo <= i - last_pl - 1 <= hi:
                j = last_pl - lbr
                if wt1[p] > wt1[j] and candles[p][3] < candles[j][3]:
                    out.append((i, "LONG", wt1[p]))
            last_pl = i
        if ph:
            if last_ph is not None and lo <= i - last_ph - 1 <= hi:
                j = last_ph - lbr
                if wt1[p] < wt1[j] and candles[p][2] > candles[j][2]:
                    out.append((i, "SHORT", wt1[p]))
            last_ph = i
    return out


def cipher_divergences(candles, wt2, ranges):
    """f_findDivs(wt2, top, bot, true) dla kazdego zakresu — jak WtDivergenceDetector."""
    out = []
    for top, bot in ranges:
        prev_top = prev_bot = None
        for i in range(4, len(candles)):
            s = wt2
            pv = s[i - 2]
            is_top = s[i - 4] < pv and s[i - 3] < pv and pv > s[i - 1] and pv > s[i] and pv >= top and pv != 0
            is_bot = s[i - 4] > pv and s[i - 3] > pv and pv < s[i - 1] and pv < s[i] and pv <= bot and pv != 0
            if is_top:
                if prev_top and candles[i - 2][2] > prev_top[1] and pv < prev_top[0]:
                    out.append((i, "SHORT", pv))
                prev_top = (pv, candles[i - 2][2])
            if is_bot:
                if prev_bot and candles[i - 2][3] < prev_bot[1] and pv > prev_bot[0]:
                    out.append((i, "LONG", pv))
                prev_bot = (pv, candles[i - 2][3])
    seen, uniq = set(), []
    for e in sorted(out):
        if (e[0], e[1]) not in seen:
            seen.add((e[0], e[1]))
            uniq.append(e)
    return uniq


VARIANTS = {
    "WAVETREND_DZ": lambda c, w1, w2: dz_divergences(c, w1),
    "CIPHER_OBA": lambda c, w1, w2: cipher_divergences(c, w2, [(45, -65), (15, -40)]),
    "CIPHER_1ZAKRES": lambda c, w1, w2: cipher_divergences(c, w2, [(45, -65)]),
}

# --- alerty TV
tv = collections.defaultdict(list)  # (coin, cls, ticker, tf) -> [(bar_close_epoch, dir)]
era = collections.defaultdict(lambda: [None, None])
for r in csv.DictReader(open(CSV)):
    tf = r["timeframe"]
    coin, cls = coin_for(r["symbol"])
    if coin is None or tf not in TF_SEC:
        continue
    t = int(dt.datetime.fromisoformat(r["detected_at_utc"].replace("Z", "+00:00")).timestamp())
    tv[(coin, cls, r["symbol"], tf)].append((t // TF_SEC[tf] * TF_SEC[tf], r["direction"]))
    e = era[r["symbol"]]
    e[0] = t if e[0] is None else min(e[0], t)
    e[1] = t if e[1] is None else max(e[1], t)

END = int(dt.datetime(2026, 11, 28, 15, 0, tzinfo=dt.timezone.utc).timestamp())
stats = collections.defaultdict(lambda: collections.Counter())
details = []
for (coin, cls, ticker, tf), events in sorted(tv.items()):
    try:
        candles = series(coin, tf)
    except FileNotFoundError:
        continue
    if len(candles) < WARMUP + 10:
        continue
    sec = TF_SEC[tf]
    # okno od pierwszego alertu NA TYM interwale — alerty na TV zakladano osobno dla kazdego
    first_tf = min(t for t, _ in events)
    last_tf = max(t for t, _ in events)
    start = max(first_tf - sec, candles[WARMUP][0] + sec)
    stop = min(END, max(last_tf, era[ticker][1] // sec * sec) + sec) if cls == "PERP" else END
    wt1, wt2 = wavetrend(candles)
    tv_in = [(t, d) for t, d in events if start <= t <= stop]
    if not tv_in:
        continue
    for name, fn in VARIANTS.items():
        ours = [(candles[i][0] + sec, d, v) for i, d, v in fn(candles, wt1, wt2)
                if start <= candles[i][0] + sec <= stop]
        used = set()
        exact = near = 0
        unmatched_tv = []
        for t, d in tv_in:
            hit = next((k for k, (c, dd, _) in enumerate(ours) if k not in used and dd == d and c == t), None)
            if hit is not None:
                used.add(hit); exact += 1; continue
            hit = next((k for k, (c, dd, _) in enumerate(ours) if k not in used and dd == d and abs(c - t) <= sec), None)
            if hit is not None:
                used.add(hit); near += 1; continue
            unmatched_tv.append((t, d))
        st = stats[(name, cls)]
        st["tv"] += len(tv_in); st["ours"] += len(ours); st["exact"] += exact; st["near"] += near
        st_tf = stats[(name, "tf:" + tf)]
        st_tf["tv"] += len(tv_in); st_tf["ours"] += len(ours); st_tf["exact"] += exact; st_tf["near"] += near
        if DETAIL and name == "WAVETREND_DZ" and cls == "HL":
            extra = [o for k, o in enumerate(ours) if k not in used]
            details.append((ticker, tf, unmatched_tv, extra))


def row(label, st):
    m = st["exact"] + st["near"]
    rec = 100 * m / st["tv"] if st["tv"] else 0
    prec = 100 * m / st["ours"] if st["ours"] else 0
    return (f"{label:28} TV={st['tv']:5} nasze={st['ours']:5} zgodne={m:5} (dokladnie {st['exact']:4}, ±1 {st['near']:3})"
            f"  pokrycie TV {rec:5.1f}%  trafnosc {prec:5.1f}%")


for cls in ("HL", "PERP", "CRYPTO", "SESJA"):
    print(f"\n=== zrodlo wykresu TV: {cls}")
    for name in VARIANTS:
        print(row(name, stats[(name, cls)]))
print("\n=== WAVETREND_DZ po interwalach (wszystkie zrodla)")
for tf in TFS:
    print(row(tf, stats[("WAVETREND_DZ", "tf:" + tf)]))
print("\n=== CIPHER_OBA po interwalach")
for tf in TFS:
    print(row(tf, stats[("CIPHER_OBA", "tf:" + tf)]))
if DETAIL:
    print("\n=== HL (te same dane): rozbieznosci WAVETREND_DZ")
    for ticker, tf, miss, extra in details:
        f = lambda t: dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%m-%d %H:%M")
        print(f"{ticker} {tf}: tylko TV {[(f(t), d) for t, d in miss]}  tylko nasze {[(f(c), d, round(v, 1)) for c, d, v in extra]}")
