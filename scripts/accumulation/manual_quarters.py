# Manual backtests by quarter (docs/momentum-accumulation-research.md 3.31, 3.32): the owner's marked levels and the
# bot's H8 alerts, replayed under the account models discussed:
#   ladder 1x       buys 10/25/50%/rest of equity per series, a core floor (% of equity) never sold, a chunk of the
#                   surplus per sell, optionally half the realised profit into never-sold spot ("skarbiec")
#   ladder + 2x     the same, and once the cash is gone further buy alerts borrow 30% of equity each, up to 2x at
#                   purchase; a sale repays the loan first
#   HODL + overlay  all capital at the first buy signal (= HODL), every later buy borrows a packet up to the cap, the
#                   next sale sells just enough to repay the loan (research 3.29)
# Funding 10.95%/year on the loan, no fees. Prices CRYPTO:BTCUSD. python3 scripts/accumulation/manual_quarters.py
import datetime as dt

APR = 0.1095
LADDER = [.10, .25, .50, 1.0]

# (date, B/S, price, note). Notes: "bez alertu" = the owner's level without a bot alert; "bot" = a bot alert the owner
# did not act on — used only once the ladder is spent (leverage), never by the 1x ladder (no cash left by then).
Q2022 = dict(name="13.06–1.11.2022 (boczny)", year=2022, start_price=None, end_price=20481,
             month_end={"06": 19950, "07": 23316, "08": 20054, "09": 19426, "10": 20496},
             events=[
 ("06-18","B",18000,""),("06-18","B",18000,""),("06-18","B",18000,""),
 ("06-19","S",20300,""),("06-20","S",20800,""),
 ("06-30","B",20000,""),("07-01","B",19000,""),
 ("07-08","S",22000,""),
 ("07-14","B",20000,""),
 ("07-19","S",21400,"bez alertu"),("07-20","S",22400,""),("07-20","S",23600,""),
 ("07-26","B",21000,""),("07-26","B",21000,""),
 ("07-27","S",22500,""),("07-30","S",24500,""),
 ("08-18","B",23000,""),("08-19","B",22000,""),("08-19","B",21500,""),("08-27","B",20000,""),("08-29","B",19600,""),
 ("08-30","S",20400,""),
 ("09-07","B",18800,""),
 ("09-09","S",19700,""),("09-09","S",20700,""),("09-09","S",21000,""),("09-09","S",21300,""),
 ("09-13","S",22700,""),
 ("09-15","B",18400,""),("09-16","B",18800,""),("09-17","B",18300,""),
 ("09-18","S",20300,""),
 ("09-19","B",19000,""),("09-21","B",19000,""),("09-22","B",18300,""),
 ("10-06","S",20300,""),
])

Q2023 = dict(name="29.12.2022–31.03.2023 (trend)", year=2023, end_price=28476,
             month_end={"12": 16529, "01": 23132, "02": 23134, "03": 28476},
             events=[
 ("12-29","B",16500,""),
 ("01-12","S",18700,""),("01-12","S",19000,""),("01-14","S",21000,""),("01-25","S",23500,""),
 ("02-07","B",23000,""),("02-10","B",21800,""),
 ("02-16","S",25100,"bez alertu"),
 ("02-25","B",23000,""),("03-03","B",22300,""),("03-09","B",21600,""),("03-10","B",20000,""),
 ("03-10","B",19621,"bot"),
 ("03-13","S",22700,"bez alertu"),("03-17","S",26800,""),("03-19","S",28300,""),
])

# The bot's H8 pair alerts (buy H8>M10>M5 -50/-50, sell H12>M10>M5 +50/+40) in the same quarter, from data/btc_m5.csv.
BOT2023 = dict(Q2023, name="bot H8, te same daty", events=[
 ("12-29","B",16521,"")] + [(d,"S",p,"") for d,p in [
 ("01-07",16938),("01-09",17126),("01-09",17327),("01-11",17549),("01-11",17913),("01-12",18151),("01-12",18701),
 ("01-12",18931),("01-13",19201),("01-13",19410),("01-13",19813),("01-14",20425),("01-14",21006),("01-16",21295),
 ("01-21",22624),("01-21",23307),("01-26",23107),("01-30",23745),("02-03",23532)]] + [
 ("02-06","B",22896,""),("02-10","B",21812,""),("02-18","S",24612,""),("02-19","S",24871,"")] + [(d,"B",p,"") for d,p in [
 ("02-25",22975),("03-03",22288),("03-08",22007),("03-08",21726),("03-09",21473),("03-09",21012),("03-09",20702),
 ("03-09",20257),("03-10",19992),("03-10",19621)]] + [(d,"S",p,"") for d,p in [
 ("03-17",26881),("03-17",27307),("03-18",27606),("03-19",28004),("03-19",28404)]])


def date(q, d):
    y = q["year"] - 1 if q["year"] == 2023 and d.startswith("12") else q["year"]
    return dt.date(y, int(d[:2]), int(d[3:]))


def run(q, model, core=0.0, chunk=1.0, skim=0.0, cap=1.0, packet=0.30, upto=None):
    cash, btc, loan, avg, vault, pend = 1000.0, 0.0, 0.0, 0.0, 0.0, 0.0
    k, last, prev_day, started = 0, None, None, False
    for d, t, p, note in q["events"]:
        if upto and date(q, d) > upto:
            break
        day = date(q, d)
        if prev_day and loan > 0:
            loan *= 1 + APR * (day - prev_day).days / 365
        prev_day = day
        eq = cash + btc * p - loan
        if t == "B":
            if last == "S":
                k = 0
            if pend > 0:
                vault += pend / p
                pend = 0
            if model == "overlay":
                if not started:
                    usd = cash
                    started = True
                else:
                    usd = min(packet * eq, cap * eq - btc * p)
                    usd = usd if usd >= 10 else 0
                    loan += usd
                    cash += usd
            elif note == "bot" and cap <= 1:
                usd = 0
            elif cash > 1:
                usd = cash if LADDER[min(k, 3)] >= 1 else min(cash, LADDER[min(k, 3)] * eq)
            elif cap > 1:
                usd = min(packet * eq, cap * eq - btc * p)
                usd = usd if usd >= 10 else 0
                loan += usd
                cash += usd
            else:
                usd = 0
            if usd > 0:
                avg = (avg * btc + usd) / (btc + usd / p)
                btc += usd / p
                cash -= usd
            k += 1
        else:
            if model == "overlay":
                q_ = loan / p
            else:
                q_ = max(chunk * max(0.0, btc - core * eq / p), loan / p)
            q_ = min(q_, btc)
            if q_ * p > 1:
                btc -= q_
                proceeds = q_ * p
                repay = min(loan, proceeds)
                loan -= repay
                cash += proceeds - repay
                prof = q_ * (p - avg)
                if skim > 0 and prof > 0:
                    cash -= skim * prof
                    pend += skim * prof
        last = t
    return cash, btc, loan, vault, pend


def equity(state, price):
    cash, btc, loan, vault, pend = state
    return cash + pend + (btc + vault) * price - loan


def report(q, label, **kw):
    out, prev = [], 1000.0
    months = list(q["month_end"].items())
    for mon, px in months:
        y = q["year"] - 1 if q["year"] == 2023 and mon == "12" else q["year"]
        last_day = (dt.date(y + (mon == "12"), 1 if mon == "12" else int(mon) + 1, 1) - dt.timedelta(days=1))
        x = equity(run(q, upto=last_day, **kw), px)
        out.append(f"{(x / prev - 1) * 100:+6.1f}%")
        prev = x
    state = run(q, **kw)
    eq = equity(state, q["end_price"])
    first_buy = next(p for _, t, p, n in q["events"] if t == "B")
    hodl = 1000 / first_buy * q["end_price"]
    print(f"{label:58s} | " + " ".join(out) + f" | {(eq / 1000 - 1) * 100:+6.1f}% | {eq / hodl:.3f} | BTC {(state[1] + state[3]) * q['end_price'] / eq * 100:4.0f}%")


for q in (Q2022, Q2023, BOT2023):
    first_buy = next(p for _, t, p, n in q["events"] if t == "B")
    print(f"\n══ {q['name']} · HODL od 1. sygnału {first_buy}: {(q['end_price'] / first_buy - 1) * 100:+.1f}% ══")
    print(f"{'model':58s} | " + " ".join(f"{m:>7s}" for m in q["month_end"]) + " |  razem  | /HODL | BTC na koniec")
    for core in (0, .3):
        for chunk in (.5, 1):
            for skim in (0, .5):
                report(q, f"drabinka 1x, core {int(core*100)}%, {int(chunk*100)}% nadwyżki, zysk→spot {int(skim*100)}%",
                       model="ladder", core=core, chunk=chunk, skim=skim)
    for core in (0, .3):
        for chunk in (.5, 1):
            report(q, f"drabinka + 30%/alert do 2x, core {int(core*100)}%, {int(chunk*100)}% nadwyżki",
                   model="ladder", core=core, chunk=chunk, cap=2.0)
    for cap in (1.25, 1.5, 2.0):
        report(q, f"HODL + nakładka do {cap}x, paczka 30%", model="overlay", cap=cap)
