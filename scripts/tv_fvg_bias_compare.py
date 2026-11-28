#!/usr/bin/env python3
"""
Strefy FVG z TradingView (fvg_zone z produ — "Fair Value Gap [LuxLemaneiro]") i biezacy bias
D1/W1 (market_bias — momentum Cipher B) zestawione z tym, co daje ta sama regula na swiecach
perpow Hyperliquid. fvg_zone nie ma czasu utworzenia, wiec strefy dopasowuje sie po rynku,
interwale, kierunku i cenach granic z tolerancja TOL (domyslnie 0.2%; indeks CRYPTO: a perp
roznia sie cena). Wynik z 2026-11-28 w docs/tradingview-to-hyperliquid.md.

Usage:
    [TOL=0.005] python3 scripts/tv_fvg_bias_compare.py <candles_dir> <config_data_dir>

    candles_dir      wynik scripts/hyperliquid_history_fetch.py
    config_data_dir  katalog z fvg_zone_*.csv i market_bias_*.csv (zapytania 3 i 4 w
                     config/data/eksport-z-produ.txt)

Liczy dwa warianty FVG: z warunkiem close[1] ze skryptu i bez niego. Biblioteka standardowa.
"""
import csv, datetime as dt, json, os, sys, collections, bisect
C, D = sys.argv[1], sys.argv[2]
MAP = {"BTCUSD":"BTC","ETHUSD":"ETH","TAOBUSD":"TAO","HYPEUSD":"HYPE","AAVEUSD":"AAVE","ALGOUSD":"ALGO","ASTER2USD":"ASTER",
 "BCHUSD":"BCH","BNBUSD":"BNB","CAKEUSD":"CAKE","CRVUSD":"CRV","DASHUSD":"DASH","DOGEUSD":"DOGE","FARTCOINUSD":"FARTCOIN",
 "FETUSD":"FET","FLOKIUSD":"kFLOKI","HBARUSD":"HBAR","ICPUSD":"ICP","INJUSD":"INJ","KASUSD":"KAS","LINKUSD":"LINK","LITLUSD":"LIT",
 "LTCUSD":"LTC","NEARUSD":"NEAR","ONDOUSD":"ONDO","PENGUPUDUSD":"PENGU","PEPEUSD":"kPEPE","PURRUSDC":"PURR","RENDERUSD":"RENDER",
 "SKY2USD":"SKY","SUIUSD":"SUI","SUPERUSD":"SUPER","VIRTUALUSD":"VIRTUAL","XLMUSD":"XLM","BONKUSD":"kBONK","TRBUSD":"TRB"}
K = {"kFLOKI":1e-3,"kPEPE":1e-3,"kBONK":1e-3}
IV = {"H1":("1h",3600),"H4":("4h",14400),"D1":("1d",86400)}
def load(coin, iv):
    m = K.get(coin, 1.0)
    return [(r["t"]//1000, float(r["o"])*m, float(r["h"])*m, float(r["l"])*m, float(r["c"])*m)
            for r in json.load(open(f"{C}/{coin.replace(':','_')}_{iv}.json"))]
def fvgs(cs, sec, with_close):
    out = []
    for i in range(2, len(cs)):
        c2, c1, c0 = cs[i-2], cs[i-1], cs[i]
        if c0[3] > c2[2] and (not with_close or c1[4] > c2[2]):
            out.append((c0[0]+sec, "LONG", c2[2], c0[3]))
        elif c0[2] < c2[3] and (not with_close or c1[4] < c2[3]):
            out.append((c0[0]+sec, "SHORT", c0[2], c2[3]))
    return out
ts = lambda s: int(dt.datetime.fromisoformat(s.replace("Z","+00:00")).timestamp()) if s else None
zones = collections.defaultdict(list)
for r in csv.DictReader(open(sorted(__import__("glob").glob(D+"/fvg_zone_*.csv"))[-1])):
    if r["symbol"] in MAP and r["timeframe"] in IV:
        first_seen = min([t for t in (ts(r["touched_at_utc"]), ts(r["filled_at_utc"])) if t] or [None]) if (r["touched_at_utc"] or r["filled_at_utc"]) else None
        zones[(r["symbol"], r["timeframe"])].append((r["direction"], float(r["lower_price"]), float(r["upper_price"]), first_seen, int(r["id"])))
TOL = float(os.environ.get("TOL", "0.002"))
for variant in (True, False):
    tot = collections.Counter()
    for (sym, tf), zs in zones.items():
        iv, sec = IV[tf]
        cs = load(MAP[sym], iv)
        ours = fvgs(cs, sec, variant)
        # window: from the earliest first_seen among this pair's zones minus 30 bars to the export
        seen = [z[3] for z in zs if z[3]]
        if not seen: continue
        start = min(seen) - 30*sec; end = ts("2026-11-28T17:00:00Z")
        ours_w = [o for o in ours if start <= o[0] <= end]
        zs_w = [z for z in zs if z[3] and z[3] >= start + 30*sec]
        used = set(); hit = 0
        for dirn, lo, hi, fs, _ in zs_w:
            best = None
            for k, (t, dd, olo, ohi) in enumerate(ours_w):
                if k in used or dd != dirn or t > fs + sec: continue
                if abs(olo-lo)/lo <= TOL and abs(ohi-hi)/hi <= TOL:
                    best = k; break
            if best is not None: used.add(best); hit += 1
        tot["tv"] += len(zs_w); tot["hit"] += hit; tot["ours"] += len(ours_w)
    print(f"FVG {'z warunkiem close[1]' if variant else 'BEZ close[1] (dzisiejsza Java)':32} TV={tot['tv']:5} odtworzone={tot['hit']:5} ({100*tot['hit']/tot['tv']:.1f}%)  nasze w oknie={tot['ours']:5} (trafnosc {100*tot['hit']/tot['ours']:.1f}%)")

# --- bias: last Cipher cross on D1 / W1 (Monday) vs market_bias
def ema(v,n):
    a,o,p=2/(n+1),[],None
    for x in v: p=x if p is None else a*x+(1-a)*p; o.append(p)
    return o
def crosses(cs, sec):
    ap=[(c[2]+c[3]+c[4])/3 for c in cs]; esa=ema(ap,9); d=ema([abs(a-e) for a,e in zip(ap,esa)],9)
    ci=[(a-e)/(0.015*x) if x else 0 for a,e,x in zip(ap,esa,d)]; w1=ema(ci,12)
    w2=[sum(w1[max(0,i-2):i+1])/len(w1[max(0,i-2):i+1]) for i in range(len(w1))]
    out=[]
    for i in range(1,len(cs)):
        if w1[i-1]<=w2[i-1] and w1[i]>w2[i]: out.append((cs[i][0]+sec,"BULLISH"))
        elif w1[i-1]>=w2[i-1] and w1[i]<w2[i]: out.append((cs[i][0]+sec,"BEARISH"))
    return out
def weekly(d1):
    out=[]; b=collections.OrderedDict()
    for c in d1:
        k=(c[0]-4*86400)//(7*86400)*(7*86400)+4*86400
        b.setdefault(k,[]).append(c)
    for k,cs in b.items():
        if len(cs)==7: out.append((k,cs[0][1],max(x[2] for x in cs),min(x[3] for x in cs),cs[-1][4]))
    return out
res=collections.Counter(); bad=[]
for r in csv.DictReader(open(sorted(__import__("glob").glob(D+"/market_bias_*.csv"))[-1])):
    if r["symbol"] not in MAP: continue
    d1=load(MAP[r["symbol"]],"1d")
    cs, sec = (d1,86400) if r["timeframe"]=="D1" else (weekly(d1),7*86400)
    if len(cs)<60: res["za_krotka_historia"]+=1; continue
    upd=ts(r["updated_at_utc"]); now=ts("2026-11-28T00:00:00Z")
    cr=[c for c in crosses(cs,sec) if c[0]<=now]
    last=cr[-1]
    same_dir = last[1]==r["status"]
    same_time = abs(last[0]-upd) <= 3600
    res[("kierunek_ok" if same_dir else "kierunek_INNY")+"/"+("czas_ok" if same_time else "czas_inny")]+=1
    if not (same_dir and same_time): bad.append((r["symbol"],r["timeframe"],r["status"],r["updated_at_utc"],last[1],dt.datetime.fromtimestamp(last[0],dt.timezone.utc).strftime("%Y-%m-%d")))
print("\nBIAS (nasze symbole, stan na eksport):", dict(res))
for b in bad: print("  ", b)
