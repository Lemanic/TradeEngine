#!/usr/bin/env python3
"""
Pobiera z Hyperliquid historie H1, H4 i D1 (perpy) dla rynkow z migracji z TradingView — wejscie
dla scripts/tv_divergence_compare.py. Plik na rynek i interwal, juz pobrane sa pomijane.

Usage:
    SSL_CERT_FILE=/etc/ssl/cert.pem python3 scripts/hyperliquid_history_fetch.py <out_dir>

Trzyma sie ~1000 wagi na minute (limit 1200/min/IP) — nie uruchamiac z maszyny produkcyjnej,
bo dzieli limit z aplikacja. 41 rynkow to ~10 minut. Biblioteka standardowa.
"""
import json, sys, time, urllib.request, os
out = sys.argv[1]
coins = ["xyz:XYZ100","xyz:GOLD","xyz:ANT","xyz:SMSN","xyz:SPCX","BTC","ETH","TAO","HYPE","AAVE","ALGO","ASTER","BCH","BNB",
         "CAKE","CRV","DASH","DOGE","FARTCOIN","FET","kFLOKI","HBAR","ICP","INJ","KAS","LINK","LIT","LTC","NEAR","ONDO",
         "PENGU","kPEPE","PURR","RENDER","SKY","SUI","SUPER","VIRTUAL","XLM","kBONK","TRB"]
now = int(time.time()*1000)
spent = 0; t0 = time.time()
def post(body):
    r = urllib.request.Request("https://api.hyperliquid.xyz/info", data=json.dumps(body).encode(), headers={"Content-Type":"application/json"})
    return json.load(urllib.request.urlopen(r, timeout=30))
for coin in coins:
    for interval, start in (("1h", now - 5000*3600_000), ("4h", now - 5000*14_400_000), ("1d", 0)):
        path = os.path.join(out, f"{coin.replace(':','_')}_{interval}.json")
        if os.path.exists(path): continue
        for attempt in range(5):
            try:
                data = post({"type":"candleSnapshot","req":{"coin":coin,"interval":interval,"startTime":start,"endTime":now}}); break
            except Exception as e:
                print("retry", coin, interval, e, flush=True); time.sleep(10)
        json.dump(data, open(path, "w"))
        spent += 20 + (len(data)+59)//60
        # keep under ~1000 weight/min
        elapsed = time.time() - t0
        if spent > elapsed/60*1000: time.sleep(spent/1000*60 - elapsed)
    print(f"{coin} done, weight {spent}, {time.time()-t0:.0f}s", flush=True)
print("FETCH DONE", flush=True)
