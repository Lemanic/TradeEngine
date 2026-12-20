#!/usr/bin/env python3
"""
Dziennik pary ETHBTC granej dwiema nogami perp na subkoncie Hyperliquid (long ETH + short BTC,
albo odwrotnie). Pobiera fille i funding z publicznego /info, odtwarza stan obu nog, liczy kurs
ETHBTC kazdego fillu i zapisuje:

    <out>/ethbtc.pine         — wklejany na BINANCE:ETHBTC (zwykly symbol, darmowy TradingView)
    <out>/ethbtc_trades.csv   — zagranie na wiersz: kursy, PnL z oplatami i fundingiem, efekt odstepu
    <out>/ethbtc_fills.csv    — fill na wiersz, z kursem ETHBTC i cena drugiej monety
    <out>/ethbtc_state.json   — pamiec miedzy uruchomieniami (fille, funding, policzone ceny)

Usage (zwykle przez scripts/pairs/ethbtc.sh, ktory czyta adres z config/pairs.env):
    python3 scripts/pairs/ethbtc_journal.py <adres_subkonta> <katalog_wyjsciowy>
    python3 scripts/pairs/ethbtc_journal.py --self-test

Rzeczy, ktorych nie widac z kodu:

- Kurs fillu = cena tej nogi / cena drugiej monety W TEJ SAMEJ CHWILI. Druga cene bierzemy ze
  swiecy 1m (interpolacja open -> close po sekundach), a gdy 1m juz nie siega (HL trzyma 5000
  swiec: 1m ~3,5 dnia), z 5m, 15m, 1h. Policzona cena trafia do state.json i nie jest liczona
  ponownie — dlatego warto uruchamiac regularnie, wtedy zawsze jest z 1m.
- Zagranie (trade) zaczyna sie, gdy konto wychodzi z zera na obu nogach, konczy, gdy obie wracaja
  do zera. Proby jedna noga (np. sam BTC) to tez zagranie, z rodzajem "jedna noga".
- Efekt odstepu: otwarcia (i osobno zamkniecia) obu nog rozkladamy na os "jaka czesc nogi juz
  zawarta" (0..1 wzgledem calej otwartej wielkosci). Na kazdym odcinku tej osi noga zawarta pozniej
  jest porownana z cena, ktora miala w chwili zawarcia drugiej nogi. Suma = ile dalo (+) albo
  zabralo (-) to, ze nogi nie szly razem. Przy zawieraniu obu naraz wychodzi prawie zero.
- Dedup filli po `tid` (startTime w userFillsByTime jest wlaczny), fundingu po (czas, coin).

Biblioteka standardowa, jak pozostale skrypty w scripts/.
"""
import csv
import json
import os
import sys
import time
import urllib.request
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

API = "https://api.hyperliquid.xyz/info"
LEGS = ("ETH", "BTC")
CANDLE_INTERVALS = (("1m", 60_000), ("5m", 300_000), ("15m", 900_000), ("1h", 3_600_000))
ACTION_WINDOW_MS = 120_000       # fille obu nog blizej niz 2 min = jedno dzialanie na wykresie
NAKED_THRESHOLD = 0.10           # roznica otwartej czesci nog > 10% = nogi rozjechane
LOCAL_TZ = ZoneInfo("Europe/Warsaw")
EPS = 1e-12


# ---------------------------------------------------------------- API

def post(body):
    req = urllib.request.Request(API, data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.load(r)
        except Exception as e:  # noqa: BLE001 — siec albo 429, ponawiamy
            if attempt == 3:
                raise
            print(f"  ponawiam ({e})", file=sys.stderr)
            time.sleep(3 * (attempt + 1))


def fetch_fills(address, since_ms):
    out, start = [], since_ms
    while True:
        page = post({"type": "userFillsByTime", "user": address, "startTime": start,
                     "aggregateByTime": False})
        out.extend(page)
        if len(page) < 2000:
            return out
        start = max(f["time"] for f in page)


def fetch_funding(address, since_ms):
    out, start = [], since_ms
    while True:
        page = post({"type": "userFunding", "user": address, "startTime": start})
        out.extend(page)
        if len(page) < 500:
            return out
        start = max(f["time"] for f in page)


def price_at(coin, t_ms):
    """Cena coina w chwili t: interpolacja open->close swiecy zawierajacej t, najmniejszy dostepny interwal."""
    for interval, length in CANDLE_INTERVALS:
        start = t_ms - t_ms % length
        candles = post({"type": "candleSnapshot",
                        "req": {"coin": coin, "interval": interval, "startTime": start, "endTime": start + length}})
        for c in candles:
            if c["t"] <= t_ms < c["t"] + length:
                frac = (t_ms - c["t"]) / length
                return float(c["o"]) + (float(c["c"]) - float(c["o"])) * frac, interval
    raise RuntimeError(f"brak swiecy {coin} dla {t_ms}")


def current_mids():
    mids = post({"type": "allMids"})
    return {c: float(mids[c]) for c in LEGS if c in mids}


# ---------------------------------------------------------------- stan i synchronizacja

def load_state(path):
    if not os.path.exists(path):
        return {"fills": [], "funding": []}
    with open(path) as f:
        return json.load(f)


def sync(state, address):
    known = {f["tid"] for f in state["fills"]}
    since = max((f["time"] for f in state["fills"]), default=0)
    new = [f for f in fetch_fills(address, since) if f["tid"] not in known]
    skipped = sorted({f["coin"] for f in new if f["coin"] not in LEGS})
    if skipped:
        print(f"  pomijam fille spoza pary: {', '.join(skipped)}")
    for f in new:
        if f["coin"] not in LEGS:
            continue
        other = "BTC" if f["coin"] == "ETH" else "ETH"
        f["otherPx"], f["otherSrc"] = price_at(other, f["time"])
        state["fills"].append(f)
    state["fills"].sort(key=lambda f: (f["time"], f["tid"]))

    seen = {(x["time"], x["delta"]["coin"]) for x in state["funding"]}
    f_since = max((x["time"] for x in state["funding"]), default=0)
    fresh = [x for x in fetch_funding(address, f_since)
             if x["delta"].get("type") == "funding" and x["delta"]["coin"] in LEGS
             and (x["time"], x["delta"]["coin"]) not in seen]
    state["funding"].extend(fresh)
    state["funding"].sort(key=lambda x: x["time"])
    return len([f for f in new if f["coin"] in LEGS]), len(fresh)


# ---------------------------------------------------------------- model

def signed(f):
    return float(f["sz"]) if f["side"] == "B" else -float(f["sz"])


def ratio_of(f):
    px = float(f["px"])
    return px / f["otherPx"] if f["coin"] == "ETH" else f["otherPx"] / px


def split_trades(fills):
    """Zagrania: od wyjscia z zera na obu nogach do powrotu obu do zera."""
    trades, cur, pos = [], None, {c: 0.0 for c in LEGS}
    for f in fills:
        if cur is None:
            cur = []
        cur.append(f)
        pos[f["coin"]] += signed(f)
        if all(abs(pos[c]) < 1e-9 for c in LEGS):
            trades.append({"fills": cur, "open": False})
            cur = None
            pos = {c: 0.0 for c in LEGS}
    if cur:
        trades.append({"fills": cur, "open": True, "pos": dict(pos)})
    return trades


def segments(events):
    """[(od, do, fill)] na osi 0..1 dla listy (ulamek, fill) w kolejnosci czasu."""
    out, acc = [], 0.0
    for frac, f in events:
        out.append((acc, acc + frac, f))
        acc += frac
    return out


def legging_effect(opens_or_closes, totals):
    """Efekt odstepu (USD) i sredni odstep nog (min, wazony czescia pozycji) dla otwarc albo zamkniec."""
    if any(totals[c] < EPS for c in LEGS):
        return 0.0, 0.0
    segs = {c: segments([(abs(signed(f)) / totals[c], f) for f in opens_or_closes[c]]) for c in LEGS}
    effect, gap_weighted = 0.0, 0.0
    for a0, a1, fa in segs["ETH"]:
        for b0, b1, fb in segs["BTC"]:
            lo, hi = max(a0, b0), min(a1, b1)
            if hi - lo < EPS:
                continue
            later, earlier = (fa, fb) if fa["time"] > fb["time"] else (fb, fa)
            share = (hi - lo) / (abs(signed(later)) / totals[later["coin"]])
            qty = signed(later) * share
            # cena noga-pozniej w chwili noga-wczesniej = otherPx fillu wczesniejszego
            effect += (earlier["otherPx"] - float(later["px"])) * qty
            gap_weighted += (hi - lo) * abs(fa["time"] - fb["time"]) / 60_000
    return effect, gap_weighted


def summarize(trade, funding, mids):
    fills = trade["fills"]
    opens = {c: [] for c in LEGS}
    closes = {c: [] for c in LEGS}
    pos = {c: 0.0 for c in LEGS}
    for f in fills:
        c, d = f["coin"], signed(f)
        (opens if abs(pos[c] + d) > abs(pos[c]) + EPS or abs(pos[c]) < EPS else closes)[c].append(f)
        pos[c] += d
    total_open = {c: sum(abs(signed(f)) for f in opens[c]) for c in LEGS}

    def vwap(fs):
        q = sum(abs(signed(f)) for f in fs)
        return sum(abs(signed(f)) * float(f["px"]) for f in fs) / q if q > EPS else None

    side = {c: (1 if opens[c] and signed(opens[c][0]) > 0 else -1 if opens[c] else 0) for c in LEGS}
    if side["ETH"] == 1 and side["BTC"] == -1:
        kind = "para long ETHBTC"
    elif side["ETH"] == -1 and side["BTC"] == 1:
        kind = "para short ETHBTC"
    elif side["ETH"] and side["BTC"]:
        kind = "obie nogi w te sama strone"
    else:
        kind = "jedna noga (" + ("ETH" if side["ETH"] else "BTC") + ")"

    start, end = fills[0]["time"], fills[-1]["time"]
    window_end = end if not trade["open"] else 2 ** 62
    fund = sum(float(x["delta"]["usdc"]) for x in funding if start < x["time"] <= window_end)
    closed_pnl = sum(float(f["closedPnl"]) for f in fills)
    fees = sum(float(f["fee"]) for f in fills)

    e_in, b_in = vwap(opens["ETH"]), vwap(opens["BTC"])
    e_out, b_out = vwap(closes["ETH"]), vwap(closes["BTC"])
    ratio_in = e_in / b_in if e_in and b_in else None
    ratio_out = e_out / b_out if e_out and b_out and not trade["open"] else None

    unreal, ratio_now = 0.0, None
    if trade["open"] and mids:
        for c in LEGS:
            avg = vwap(opens[c])
            if avg and abs(pos[c]) > EPS:
                unreal += (mids[c] - avg) * pos[c]
        ratio_now = mids["ETH"] / mids["BTC"]

    eff_open, gap_open = legging_effect(opens, total_open)
    eff_close, gap_close = legging_effect(closes, total_open) if not trade["open"] else (0.0, 0.0)
    ratio_ref = ratio_out if ratio_out else ratio_now
    return {
        "kind": kind, "open": trade["open"], "start": start, "end": end,
        "eth_qty": total_open["ETH"], "btc_qty": total_open["BTC"],
        "eth_ntl": (e_in or 0) * total_open["ETH"], "btc_ntl": (b_in or 0) * total_open["BTC"],
        "ratio_in": ratio_in, "ratio_out": ratio_out, "ratio_now": ratio_now,
        "ratio_move_pct": (ratio_ref / ratio_in - 1) * 100 if ratio_in and ratio_ref else None,
        "closed_pnl": closed_pnl, "fees": fees, "funding": fund, "unrealized": unreal,
        "net": closed_pnl - fees + fund + unreal,
        "leg_open": eff_open, "leg_close": eff_close, "gap_open_min": gap_open, "gap_close_min": gap_close,
        "side": side,
    }


def actions(trade):
    """Fille zgrupowane w dzialania (okno 2 min) ze stanem nog po kazdym."""
    out, pos, peak = [], {c: 0.0 for c in LEGS}, {c: 0.0 for c in LEGS}
    for f in trade["fills"]:
        if out and f["time"] - out[-1]["fills"][-1]["time"] <= ACTION_WINDOW_MS:
            act = out[-1]
        else:
            act = {"fills": []}
            out.append(act)
        act["fills"].append(f)
        pos[f["coin"]] += signed(f)
        peak[f["coin"]] = max(peak[f["coin"]], abs(pos[f["coin"]]))
        act["pos"] = dict(pos)
        act["peak"] = dict(peak)
    for act in out:
        delta = {c: sum(signed(f) for f in act["fills"] if f["coin"] == c) for c in LEGS}
        before = {c: act["pos"][c] - delta[c] for c in LEGS}
        grows = [c for c in LEGS if abs(delta[c]) > EPS and abs(act["pos"][c]) > abs(before[c]) + EPS]
        shrinks = [c for c in LEGS if abs(delta[c]) > EPS and c not in grows]
        act["delta"], act["grows"], act["shrinks"] = delta, grows, shrinks
        act["time"] = act["fills"][0]["time"]
        q = sum(abs(signed(f)) * ratio_of(f) for f in act["fills"])
        act["ratio"] = q / sum(abs(signed(f)) for f in act["fills"])
        frac = {c: abs(act["pos"][c]) / act["peak"][c] if act["peak"][c] > EPS else 0.0 for c in LEGS}
        act["naked"] = abs(frac["ETH"] - frac["BTC"]) > NAKED_THRESHOLD
    return out


# ---------------------------------------------------------------- wyjscie

def ts(ms):
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).astimezone(LOCAL_TZ).strftime("%Y-%m-%d %H:%M:%S")


def num(x, p=8):
    return "" if x is None else f"{x:.{p}f}"


def write_fills_csv(path, fills):
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["czas", "coin", "kierunek", "ilosc", "cena", "cena_drugiej", "zrodlo_drugiej",
                    "kurs_ethbtc", "closedPnl", "fee", "tid"])
        for x in fills:
            w.writerow([ts(x["time"]), x["coin"], x["dir"], x["sz"], x["px"], num(x["otherPx"], 4),
                        x["otherSrc"], num(ratio_of(x), 6), x["closedPnl"], x["fee"], x["tid"]])


def write_trades_csv(path, rows):
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["nr", "rodzaj", "status", "start", "koniec", "eth_ilosc", "btc_ilosc", "eth_usd", "btc_usd",
                    "kurs_wejscia", "kurs_wyjscia_lub_teraz", "ruch_kursu_pct", "closedPnl", "oplaty", "funding",
                    "niezrealizowany", "wynik_netto", "efekt_odstepu_wejscie", "efekt_odstepu_wyjscie",
                    "sredni_odstep_wejscie_min", "sredni_odstep_wyjscie_min"])
        for i, r in enumerate(rows, 1):
            w.writerow([i, r["kind"], "otwarte" if r["open"] else "zamkniete", ts(r["start"]),
                        "" if r["open"] else ts(r["end"]), num(r["eth_qty"], 6), num(r["btc_qty"], 6),
                        num(r["eth_ntl"], 2), num(r["btc_ntl"], 2), num(r["ratio_in"], 6),
                        num(r["ratio_out"] or r["ratio_now"], 6), num(r["ratio_move_pct"], 2),
                        num(r["closed_pnl"], 4), num(r["fees"], 4), num(r["funding"], 4), num(r["unrealized"], 4),
                        num(r["net"], 4), num(r["leg_open"], 4), num(r["leg_close"], 4),
                        num(r["gap_open_min"], 1), num(r["gap_close_min"], 1)])


def action_text(act):
    parts = []
    for c in LEGS:
        d = act["delta"][c]
        if abs(d) > EPS:
            parts.append(f"{c} {'+' if d > 0 else '−'}{abs(d):g}")
        elif any(f["coin"] == c for f in act["fills"]):
            gross = max(abs(signed(f)) for f in act["fills"] if f["coin"] == c)
            parts.append(f"{c} ±{gross:g}")   # otwarte i zamkniete w tym samym dzialaniu
    return " / ".join(parts)


def action_usd_text(act):
    """Jak action_text, ale wartosc w USD (ilosc x cena fillu) zamiast ilosci monet — do podpowiedzi."""
    parts = []
    for c in LEGS:
        fs = [f for f in act["fills"] if f["coin"] == c]
        if not fs:
            continue
        if abs(act["delta"][c]) > EPS:
            usd = sum(signed(f) * float(f["px"]) for f in fs)
            parts.append(f"{c} {'+' if usd > 0 else '−'}{abs(usd):.2f}$")
        else:
            gross = max(abs(signed(f)) * float(f["px"]) for f in fs)
            parts.append(f"{c} ±{gross:.2f}$")   # otwarte i zamkniete w tym samym dzialaniu
    return " / ".join(parts)


def pine_string(s):
    return s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")


KIND_ENTRY, KIND_EXIT, KIND_LEG_ADD, KIND_LEG_CUT, KIND_OTHER = 1, 2, 3, 4, 5


def pine_events(trades, rows):
    """Dzialania jako zdarzenia na wykres: (czas, kurs, rodzaj, kupno kursu?, tekst, podpowiedz)."""
    events, naked = [], []
    for t, r in zip(trades, rows):
        pair = r["kind"].startswith("para")
        acts = actions(t)
        for i, act in enumerate(acts):
            if pair and act["naked"]:
                naked.append((act["time"], acts[i + 1]["time"] if i + 1 < len(acts) else None))
            both = len(act["grows"]) + len(act["shrinks"]) == 2 and not (act["grows"] and act["shrinks"])
            opening = bool(act["grows"]) and not act["shrinks"]
            long_pair = r["side"]["ETH"] > 0 if r["side"]["ETH"] else r["side"]["BTC"] < 0
            buys_ratio = opening == long_pair       # wejscie w long albo zamkniecie shorta = "kupno" kursu
            price = f"{act['ratio']:.6f}"
            if not pair:
                kind, txt = KIND_OTHER, f"{action_text(act)} · {price}"
            elif both:
                kind = KIND_ENTRY if opening else KIND_EXIT
                txt = f"{'WEJŚCIE' if opening else 'WYJŚCIE'} {price}"
            else:
                kind = KIND_LEG_ADD if opening else KIND_LEG_CUT
                txt = f"{'+' if opening else '−'}{'/'.join(act['grows'] + act['shrinks'])} {price}"
            tip = (f"{ts(act['time'])} (Warszawa)\n{action_usd_text(act)}\nkurs ETHBTC {act['ratio']:.6f}\n"
                   f"po: ETH {round(act['pos']['ETH'], 8) + 0:g}, BTC {round(act['pos']['BTC'], 8) + 0:g}"
                   + ("\nNOGI ROZJECHANE" if act["naked"] and pair else ""))
            events.append((act["time"], act["ratio"], kind, buys_ratio, txt, tip))
    events.sort(key=lambda e: e[0])
    return events, naked


def write_pine(path, trades, rows):
    """
    Znaczniki trafiaja na swiece, w ktorej byl fill, na kazdym interwale wykresu: skrypt na kazdej swiecy
    zbiera zdarzenia z [time, time_close). Trojkat pod swieca (kupno kursu) albo nad nia (sprzedaz),
    dalej etykieta z kursem fillu. Kilka zdarzen w jednej swiecy = jedna etykieta.
    """
    events, naked = pine_events(trades, rows)
    n_pairs = len([r for r in rows if r["kind"].startswith("para")])
    L = ["//@version=5",
         "// Wygenerowane przez scripts/pairs/ethbtc_journal.py — nie edytowac recznie, uruchomic ponownie.",
         "// Wklejac na BINANCE:ETHBTC. Kurs znacznikow liczony z filli na Hyperliquid (perpy ETH i BTC),",
         "// wiec trojkat moze lezec minimalnie obok swiecy Binance. Najechanie na etykiete = szczegoly.",
         f"indicator('ETHBTC dziennik HL ({n_pairs} par)', overlay=true, max_labels_count=500, max_lines_count=500)",
         "showOther = input.bool(true, 'Pokaż próby jedną nogą')",
         "showTable = input.bool(true, 'Tabela zagrań')",
         "showNaked = input.bool(true, 'Tło: nogi rozjechane')",
         "",
         "var evT = array.new_int()",
         "var evPx = array.new_float()",
         "var evKind = array.new_int()   // 1 wejscie para, 2 wyjscie para, 3 +jedna noga, 4 -jedna noga, 5 proba jedna noga",
         "var evBuy = array.new_bool()   // true = kupno kursu ETHBTC (etykieta pod swieca)",
         "var evTxt = array.new_string()",
         "var evTip = array.new_string()",
         "var nkFrom = array.new_int()",
         "var nkTo = array.new_int()     // 0 = nadal rozjechane",
         ""]
    pushes = []
    for t, px, kind, buy, txt, tip in events:
        pushes += [f"array.push(evT, {t})", f"array.push(evPx, {px:.8f})", f"array.push(evKind, {kind})",
                   f"array.push(evBuy, {'true' if buy else 'false'})",
                   f"array.push(evTxt, '{pine_string(txt)}')", f"array.push(evTip, '{pine_string(tip)}')"]
    for a, b in naked:
        pushes += [f"array.push(nkFrom, {a})", f"array.push(nkTo, {b or 0})"]
    # Pine odrzuca bardzo dlugie bloki if, wiec wypelnianie idzie w kawalkach; kazdy biegnie raz, na 1. swiecy
    for i in range(0, len(pushes), 60):
        L.append("if barstate.isfirst")
        L += ["    " + p for p in pushes[i:i + 60]]
    L += ["",
          "kindColor(kd) => kd == 1 ? color.green : kd == 2 ? color.red : kd == 3 ? color.teal : kd == 4 ? color.orange : color.gray",
          "",
          "// zdarzenia tej swiecy: [time, time_close); zdarzenia sprzed poczatku historii wykresu sa pomijane",
          "var int k = 0",
          "string buyTxt = ''",
          "string sellTxt = ''",
          "string buyTip = ''",
          "string sellTip = ''",
          "float buyPx = na",
          "float sellPx = na",
          "color buyCol = na",
          "color sellCol = na",
          "// v5 liczy obie strony `and`, wiec straznik indeksu musi byc ternarny (inaczej evT[size] = blad)",
          "while (k < array.size(evT) ? array.get(evT, k) < time_close : false)",
          "    if array.get(evT, k) >= time",
          "        kind = array.get(evKind, k)",
          "        if kind != 5 or showOther",
          "            if array.get(evBuy, k)",
          "                buyTxt := buyTxt == '' ? array.get(evTxt, k) : buyTxt + '\\n' + array.get(evTxt, k)",
          "                buyTip := buyTip == '' ? array.get(evTip, k) : buyTip + '\\n\\n' + array.get(evTip, k)",
          "                buyPx := array.get(evPx, k)",
          "                buyCol := kindColor(kind)",
          "            else",
          "                sellTxt := sellTxt == '' ? array.get(evTxt, k) : sellTxt + '\\n' + array.get(evTxt, k)",
          "                sellTip := sellTip == '' ? array.get(evTip, k) : sellTip + '\\n\\n' + array.get(evTip, k)",
          "                sellPx := array.get(evPx, k)",
          "                sellCol := kindColor(kind)",
          "    k += 1",
          "",
          "// trojkat pod swieca (kupno kursu) albo nad nia (sprzedaz); dokladny kurs jest w etykiecie.",
          "// Etykieta odsunieta o ATR, zeby nie zaslaniala trojkata na zadnym interwale.",
          "atr = ta.atr(14)",
          "plotshape(not na(buyPx), 'Kupno kursu', shape.triangleup, location.belowbar, buyCol, size=size.small)",
          "plotshape(not na(sellPx), 'Sprzedaż kursu', shape.triangledown, location.abovebar, sellCol, size=size.small)",
          "if buyTxt != ''",
          "    label.new(bar_index, low - 1.2 * atr, buyTxt, yloc=yloc.price, style=label.style_label_up, color=buyCol, "
          "textcolor=color.white, size=size.normal, tooltip=buyTip)",
          "if sellTxt != ''",
          "    label.new(bar_index, high + 1.2 * atr, sellTxt, yloc=yloc.price, style=label.style_label_down, "
          "color=sellCol, textcolor=color.white, size=size.normal, tooltip=sellTip)",
          "",
          "// tlo, gdy jedna noga jest zamknieta (albo otwarta) bardziej niz druga",
          "bool isNaked = false",
          "if showNaked and array.size(nkFrom) > 0",
          "    for i = 0 to array.size(nkFrom) - 1",
          "        a = array.get(nkFrom, i)",
          "        b = array.get(nkTo, i)",
          "        if time_close > a and (b == 0 or time <= b)",
          "            isNaked := true",
          "bgcolor(isNaked ? color.new(color.orange, 85) : na, title='Nogi rozjechane')"]

    # linia sredniego kursu wejscia, od wejscia do wyjscia (albo do teraz)
    draws = []
    for r in rows:
        if r["kind"].startswith("para") and r["ratio_in"]:
            right = "time" if r["open"] else str(r["end"])
            col = "color.blue" if r["open"] else ("color.green" if r["net"] >= 0 else "color.red")
            draws.append(f"line.new({r['start']}, {r['ratio_in']:.8f}, {right}, {r['ratio_in']:.8f}, "
                         f"xloc=xloc.bar_time, color=color.new({col}, 30), style=line.style_dashed, width=1)")
    if draws:
        L += ["", "var bool drawn = false"]
        for i in range(0, len(draws), 40):
            L.append("if barstate.islast and not drawn")
            L += ["    " + d for d in draws[i:i + 40]]
        L.append("if barstate.islast\n    drawn := true")

    pairs = [r for r in rows if r["kind"].startswith("para")][-8:]
    if pairs:
        L += ["", f"var table tb = table.new(position.top_right, 6, {len(pairs) + 1}, "
                  "bgcolor=color.new(color.black, 15), border_width=1)",
              "if barstate.islast and showTable"]
        for j, h in enumerate(["start", "kurs we", "kurs wy/teraz", "ruch %", "netto USD", "odstęp nóg USD"]):
            L.append(f"    table.cell(tb, {j}, 0, '{h}', text_color=color.white, text_size=size.small)")
        for i, r in enumerate(pairs, 1):
            cells = [ts(r["start"])[:16] + (" ●" if r["open"] else ""), num(r["ratio_in"], 6),
                     num(r["ratio_out"] or r["ratio_now"], 6), num(r["ratio_move_pct"], 2), num(r["net"], 2),
                     num(r["leg_open"] + r["leg_close"], 2)]
            colr = "color.lime" if r["net"] >= 0 else "color.red"
            for j, c in enumerate(cells):
                L.append(f"    table.cell(tb, {j}, {i}, '{c}', text_color={colr if j == 4 else 'color.white'}, "
                         "text_size=size.small)")
    with open(path, "w") as f:
        f.write("\n".join(L) + "\n")


def print_summary(rows):
    for i, r in enumerate(rows, 1):
        status = "OTWARTE" if r["open"] else "zamknięte"
        print(f"  #{i} {ts(r['start'])[:16]}  {r['kind']:<22} {status:<9} "
              f"kurs {num(r['ratio_in'], 6) or '-'} → {num(r['ratio_out'] or r['ratio_now'], 6) or '-'} "
              f"({num(r['ratio_move_pct'], 2) or '-'}%)  netto {r['net']:+.2f} USD "
              f"[pnl {r['closed_pnl']:+.2f}, opłaty −{r['fees']:.2f}, funding {r['funding']:+.3f}"
              + (f", niezreal. {r['unrealized']:+.2f}" if r["open"] else "") + "]"
              + (f"  odstęp nóg {r['leg_open'] + r['leg_close']:+.2f} USD" if r["kind"].startswith("para") else ""))


def run(address, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    state_path = os.path.join(out_dir, "ethbtc_state.json")
    state = load_state(state_path)
    n_fills, n_fund = sync(state, address)
    with open(state_path + ".tmp", "w") as f:
        json.dump(state, f)
    os.replace(state_path + ".tmp", state_path)
    print(f"Nowe fille: {n_fills}, nowe wpisy fundingu: {n_fund}, razem filli: {len(state['fills'])}")

    trades = split_trades(state["fills"])
    mids = current_mids() if any(t["open"] for t in trades) else {}
    rows = [summarize(t, state["funding"], mids) for t in trades]
    write_fills_csv(os.path.join(out_dir, "ethbtc_fills.csv"), state["fills"])
    write_trades_csv(os.path.join(out_dir, "ethbtc_trades.csv"), rows)
    write_pine(os.path.join(out_dir, "ethbtc.pine"), trades, rows)
    print_summary(rows)
    print(f"Zapisane w {out_dir}: ethbtc.pine, ethbtc_trades.csv, ethbtc_fills.csv")


# ---------------------------------------------------------------- self-test (bez sieci)

def _fill(t, coin, side, sz, px, other, pnl="0", fee="0"):
    return {"time": t, "coin": coin, "side": side, "sz": str(sz), "px": str(px), "otherPx": other,
            "otherSrc": "test", "closedPnl": pnl, "fee": fee, "tid": t * 10 + (coin == "BTC"), "dir": ""}


def self_test():
    m = 60_000
    # nogi razem: brak efektu odstepu
    together = [_fill(0, "ETH", "B", 1, 2000, 50000), _fill(1, "BTC", "A", 0.04, 50000, 2000),
                _fill(10 * m, "ETH", "A", 1, 2100, 50000), _fill(10 * m + 1, "BTC", "B", 0.04, 50000, 2100)]
    t = split_trades(together)
    assert len(t) == 1 and not t[0]["open"]
    r = summarize(t[0], [], {})
    assert r["kind"] == "para long ETHBTC"
    assert abs(r["ratio_in"] - 0.04) < 1e-12 and abs(r["ratio_out"] - 0.042) < 1e-12
    assert abs(r["leg_open"]) < 1e-9 and abs(r["leg_close"]) < 1e-9

    # ETH zamkniete, BTC 30 min pozniej po 49000 (w chwili zamkniecia ETH bylo 50000):
    # short BTC odkupiony taniej o 1000 * 0.04 = +40 USD dzieki odstepowi
    stagger = together[:3] + [_fill(40 * m, "BTC", "B", 0.04, 49000, 2100)]
    r = summarize(split_trades(stagger)[0], [], {})
    assert abs(r["leg_close"] - 40.0) < 1e-9, r["leg_close"]
    assert abs(r["gap_close_min"] - 30.0) < 1e-9
    # sredni odstep wazony: transze 0..0.5 (10 min) i 0.5..1 (10 min) -> 10 min
    assert abs(summarize(split_trades(together[:2] + [_fill(10 * m, "ETH", "A", 0.5, 2100, 50000),
               _fill(20 * m, "BTC", "B", 0.04, 51000, 2080), _fill(30 * m, "ETH", "A", 0.5, 2050, 51500)])[0],
               [], {})["gap_close_min"] - 10.0) < 1e-9

    # zamkniecie w transzach: ETH 50% po 2100 (BTC wtedy 50000), BTC cale po 51000, potem ETH reszta po 2050
    # odcinek 0..0.5: BTC pozniej -> (50000-51000)*0.02 = -20; odcinek 0.5..1: ETH pozniej (BTC wczesniej,
    # ETH bylo wtedy 2080) -> (2050-2080)*(-0.5) = ... sprzedaz po 2050 zamiast 2080 = -15
    tranches = together[:2] + [_fill(10 * m, "ETH", "A", 0.5, 2100, 50000),
                               _fill(20 * m, "BTC", "B", 0.04, 51000, 2080),
                               _fill(30 * m, "ETH", "A", 0.5, 2050, 51500)]
    r = summarize(split_trades(tranches)[0], [], {})
    assert abs(r["leg_close"] - (-35.0)) < 1e-9, r["leg_close"]

    # proba jedna noga, potem para: dwa zagrania
    probe = [_fill(0, "BTC", "B", 0.01, 50000, 2000), _fill(m, "BTC", "A", 0.01, 50010, 2000)] + \
            [dict(f, time=f["time"] + 5 * m, tid=f["tid"] + 999) for f in together]
    ts_ = split_trades(probe)
    assert [summarize(x, [], {})["kind"] for x in ts_] == ["jedna noga (BTC)", "para long ETHBTC"]

    # otwarte zagranie: niezrealizowany z mids, funding tylko z okna zagrania
    open_t = split_trades(together[:2])
    assert open_t[0]["open"]
    fund = [{"time": -5, "delta": {"usdc": "9", "coin": "ETH"}}, {"time": 3600_000, "delta": {"usdc": "-0.5", "coin": "ETH"}}]
    r = summarize(open_t[0], fund, {"ETH": 2200, "BTC": 50000})
    assert abs(r["unrealized"] - 200.0) < 1e-9 and abs(r["funding"] + 0.5) < 1e-12
    assert abs(r["ratio_move_pct"] - 10.0) < 1e-9

    # dzialania: zamkniecie ETH bez BTC = rozjechane nogi
    acts = actions(split_trades(stagger)[0])
    assert [a["naked"] for a in acts] == [False, True, False]
    # zdarzenia na wykres: wejscie para = kupno kursu, zamkniecie samego ETH = -ETH (sprzedaz), potem -BTC
    ev, nk = pine_events(split_trades(stagger), [summarize(x, [], {}) for x in split_trades(stagger)])
    assert [(e[2], e[3]) for e in ev] == [(KIND_ENTRY, True), (KIND_LEG_CUT, False), (KIND_LEG_CUT, False)], ev
    assert ev[0][4] == "WEJŚCIE 0.040000" and ev[1][4] == "−ETH 0.042000"
    assert ev[0][5].split("\n")[1] == "ETH +2000.00$ / BTC −2000.00$", ev[0][5]
    assert ev[1][5].split("\n")[1] == "ETH −2100.00$", ev[1][5]
    assert nk == [(10 * m, 40 * m)]
    print("self-test OK")


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    elif len(sys.argv) == 3:
        run(sys.argv[1], sys.argv[2])
    else:
        print(__doc__)
        sys.exit(2)
