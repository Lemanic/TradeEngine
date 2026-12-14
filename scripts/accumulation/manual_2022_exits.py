# Manual backtest 2022-06-13 .. 2022-11-01 (docs/momentum-accumulation-research.md 3.31): the owner's marked buy/sell
# levels, replayed under different exit rules. Prices: CRYPTO:BTCUSD daily closes. python3 scripts/accumulation/manual_2022_exits.py
import itertools, sys
# (date, B/S, price, manual size, note)  manual: buys = % of equity, sells = % of BTC held (my reading of the notes)
E = [
 ("06-18","B",18000,.10,""),("06-18","B",18000,.25,""),("06-18","B",18000,.50,""),
 ("06-19","S",20300,.20,""),("06-20","S",20800,.25,""),
 ("06-30","B",20000,.10,""),("07-01","B",19000,.25,""),
 ("07-08","S",22000,.20,""),
 ("07-14","B",20000,.10,""),
 ("07-19","S",21400,.075,"bez alertu"),("07-20","S",22400,.10,""),("07-20","S",23600,.30,"keylevel"),
 ("07-26","B",21000,.175,""),("07-26","B",21000,.175,""),
 ("07-27","S",22500,.20,""),("07-30","S",24500,.40,""),
 ("08-14","S",24500,0,"pominięty"),
 ("08-18","B",23000,.10,""),("08-19","B",22000,.25,""),("08-19","B",21500,.50,""),("08-27","B",20000,1,"reszta"),("08-29","B",19600,1,"reszta"),
 ("08-30","S",20400,.10,""),
 ("09-07","B",18800,.10,""),
 ("09-09","S",19700,.10,""),("09-09","S",20700,.10,""),("09-09","S",21000,.10,""),("09-09","S",21300,.20,""),
 ("09-13","S",22700,.30,""),
 ("09-15","B",18400,.10,""),("09-16","B",18800,.10,""),("09-17","B",18300,.15,""),
 ("09-18","S",20300,.20,""),
 ("09-19","B",19000,.10,""),("09-21","B",19000,.10,""),("09-22","B",18300,.10,""),
 ("10-06","S",20300,.20,""),
]
MONTH_END = {"06":19950,"07":23316,"08":20054,"09":19426,"10":20496}
END_PRICE = 20481   # 2022-11-01 close
START = 1000.0
HODL13 = 22458      # 2022-06-13 close, start of the observation
LADDER = [.10,.25,.50,1.0]

def run(mode, param, chunk, skip_aug14=True, manual=False):
    cash, btc = START, 0.0
    k = 0                 # index in the buy ladder
    series_units = 0.0    # coins bought in the last buy series
    sold_of_series = 0.0
    last = None
    months = {}
    nb = ns = 0
    for d,t,p,m,note in E:
        if skip_aug14 and note=="pominięty": continue
        if t=="B":
            if last=="S": k=0; series_units=0; sold_of_series=0
            eq = cash+btc*p
            share = m if manual else LADDER[min(k,3)]
            usd = cash if share>=1 else min(cash, share*eq)
            if usd>1:
                btc += usd/p; cash -= usd; series_units += usd/p; nb+=1
            k+=1
        else:
            eq = cash+btc*p
            if manual:
                q = btc*m
            else:
                if mode=="all": sellable = btc
                elif mode=="core": sellable = max(0, btc - param*eq/p)
                elif mode=="series": sellable = max(0, param*series_units - sold_of_series)
                q = sellable*chunk
            q=min(q,btc)
            if q*p>1:
                btc-=q; cash+=q*p; sold_of_series+=q; ns+=1
        last=t
        months[d[:2]]=None
        mm=d[:2]
    return cash, btc, nb, ns

def monthly(mode,param,chunk,manual=False,skip=True):
    # replay month by month to read equity at month ends
    out=[]
    for mon,px in MONTH_END.items():
        global E
        full=E
        E=[e for e in full if e[0][:2]<=mon]
        c,b,_,_=run(mode,param,chunk,skip,manual)
        E=full
        out.append(c+b*px)
    return out

strategies=[("Twoje notatki (moje odczytanie kwot)","manual",0,0)]
for ch in (0.25,0.5,1.0):
    strategies.append((f"wszystko sprzedawalne, {int(ch*100)}% na alert","all",0,ch))
for c in (0.2,0.3,0.5,0.7):
    for ch in (0.25,0.5,1.0):
        strategies.append((f"core {int(c*100)}% kapitału, {int(ch*100)}% nadwyżki na alert","core",c,ch))
for x in (0.25,0.5,0.75):
    for ch in (0.25,0.5,1.0):
        strategies.append((f"maks. {int(x*100)}% dokładek, {int(ch*100)}% na alert","series",x,ch))

hold13=START/HODL13; hold18=START/18000
print(f"HODL od 13.06 (22 458): {hold13*END_PRICE:.0f} USD, {hold13:.5f} BTC | HODL od 18.06 (18 000): {hold18*END_PRICE:.0f} USD, {hold18:.5f} BTC")
hm13=[hold13*px for px in MONTH_END.values()]
print("HODL13 miesięcznie:", [round(x) for x in hm13])
rows=[]
for name,mode,param,ch in strategies:
    for skip in (True,False):
        man = mode=="manual"
        if man and not skip: continue
        c,b,nb,ns=run(mode,param,ch,skip,man)
        eq=c+b*END_PRICE
        mon=monthly(mode,param,ch,man,skip)
        rows.append((name+("" if skip else " +alert 14.08"),eq,b,c,b+c/END_PRICE,nb,ns,mon))
rows.sort(key=lambda r:-r[1])
print(f"{'strategia':52s} | kapitał 1.11 | wynik | BTC  | gotówka | 'w BTC' vs HODL13 | vs HODL18 | VI    VII   VIII  IX    X (koniec mies.)")
for n,eq,b,c,inbtc,nb,ns,mon in rows:
    print(f"{n:52s} | {eq:7.0f} | {eq/START*100-100:+5.1f}% | {b*END_PRICE/eq*100:3.0f}% | {c:6.0f} | {eq/(hold13*END_PRICE):.3f} | {eq/(hold18*END_PRICE):.3f} | "+"  ".join(f"{m:5.0f}" for m in mon))

# Part 2: part of every realised profit goes into spot that is never sold ("skarbiec"), bought at the next buy alert
# (or at once, at the sale price). Trading part: core c% of trading equity, chunk of the surplus per sell alert.
def run_skim(core, chunk, skim, when, upto=None):
    cash, btc, avg, vault, pend = START, 0.0, 0.0, 0.0, 0.0
    k = 0; last = None
    for d,t,p,_,note in E:
        if note=="pominięty": continue
        if upto and d[:2] > upto: break
        if t=="B":
            if last=="S": k=0
            if pend>0: vault += pend/p; pend = 0
            eq = cash+btc*p
            usd = cash if LADDER[min(k,3)]>=1 else min(cash, LADDER[min(k,3)]*eq)
            if usd>1: avg=(avg*btc+usd)/(btc+usd/p); btc+=usd/p; cash-=usd
            k+=1
        else:
            eq = cash+btc*p
            q = min(btc, max(0, btc-core*eq/p)*chunk)
            if q*p>1:
                prof = max(0, q*(p-avg)); btc-=q; cash+=q*p
                if prof>0 and skim>0:
                    cash -= skim*prof
                    if when=="now": vault += skim*prof/p
                    else: pend += skim*prof
        last=t
    return cash+pend, btc, vault

print("\n── zysk do skarbca (spot, nigdy niesprzedawany) ──")
for core,chunk,lab in [(0,.5,"wszystko, 50% na alert"),(.3,1,"core 30%, 100% nadwyżki"),(.3,.5,"core 30%, 50% nadwyżki")]:
    for skim,when in [(0,"next"),(.25,"next"),(.5,"next"),(1,"next"),(.5,"now")]:
        c,b,v = run_skim(core,chunk,skim,when)
        eq = c+(b+v)*END_PRICE
        print(f"{lab:26s} {int(skim*100):3d}% zysku → spot {'od razu' if when=='now' else 'przy następnym buy':18s} | {eq:5.0f} | {eq/START*100-100:+5.1f}% | BTC {(b+v)*END_PRICE/eq*100:3.0f}% | skarbiec {v:.4f} BTC")
