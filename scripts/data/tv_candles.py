"""TradingView exports (time,open,high,low,close; UNIX seconds) into data/btc_m5.csv, checked first.

  python3 scripts/data/tv_candles.py check  <m5 files...>            # gaps in each file, overlaps equal?
  python3 scripts/data/tv_candles.py merge  <m5 files...>            # + write data/btc_m5.csv (old one backed up)
  python3 scripts/data/tv_candles.py compare <export.csv> <minutes|D|W|M> [m5.csv]
                                                                      # candles built from M5 vs a TradingView export

Buckets as in the app (CandleBuckets): aligned to UTC from the epoch; W1 from Monday; months by the calendar.
A merge refuses to write when two files disagree on a candle they both have.
"""
import csv
import datetime as dt
import os
import shutil
import sys

M5 = 300
TARGET = "data/btc_m5.csv"
TOL = 1e-6


def load(path):
    with open(path) as f:
        rows = list(csv.reader(f))
    if rows[0][0] != "time":
        raise SystemExit(f"{path}: expected the header time,open,high,low,close, got {rows[0]}")
    return {int(float(r[0])): tuple(float(x) for x in r[1:5]) for r in rows[1:] if r}


def ts(t):
    return dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%d %H:%M")


def gaps(candles, step=M5):
    keys = sorted(candles)
    return [(a, b, (b - a) // step - 1) for a, b in zip(keys, keys[1:]) if b - a != step]


def same(a, b):
    return all(abs(x - y) <= TOL * max(1.0, abs(y)) for x, y in zip(a, b))


def check(paths):
    files = [(p, load(p)) for p in paths]
    for p, c in files:
        g = gaps(c)
        print(f"{p}: {len(c)} świec, {ts(min(c))} → {ts(max(c))}, dziur: {len(g)}"
              + ("" if not g else f", np. {[(ts(a), n) for a, b, n in g[:5]]}"))
    ok = True
    for i, (pa, a) in enumerate(files):
        for pb, b in files[i + 1:]:
            common = sorted(set(a) & set(b))
            diff = [t for t in common if not same(a[t], b[t])]
            if common:
                print(f"zakładka {pa} × {pb}: {len(common)} świec ({ts(common[0])} → {ts(common[-1])}), różnych: {len(diff)}"
                      + ("" if not diff else f", np. {ts(diff[0])}: {a[diff[0]]} vs {b[diff[0]]}"))
            ok &= not diff
    return files, ok


def finished(path, candles):
    """An export made during the day ends with a candle still running: drop what closes after the file was written."""
    written = os.path.getmtime(path)
    unfinished = [t for t in candles if t + M5 > written]
    for t in unfinished:
        del candles[t]
    if unfinished:
        print(f"{path}: pominięta niezamknięta świeca {', '.join(ts(t) for t in unfinished)}")
    return candles


def merge(paths):
    for p in paths:
        finished(p, load(p))   # report only; check() reloads
    files, ok = check(paths + [TARGET])
    if not ok:
        raise SystemExit("pliki różnią się na wspólnych świecach — nic nie zapisano")
    merged = {}
    for p, c in files:
        merged.update(c if p == TARGET else finished(p, c))
    g = gaps(merged)
    # never overwrite an earlier backup: the first one of a day is the file before any merge that day
    backup = TARGET.replace(".csv", f".before-{dt.datetime.now():%Y%m%d-%H%M}.csv")
    shutil.copyfile(TARGET, backup)
    with open(TARGET, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["time", "open", "high", "low", "close"])
        for t in sorted(merged):
            w.writerow([t, *[repr(x) if x != int(x) else int(x) for x in merged[t]]])
    print(f"zapisano {TARGET}: {len(merged)} świec, {ts(min(merged))} → {ts(max(merged))}, dziur: {len(g)}"
          + ("" if not g else f" {[(ts(a), n) for a, b, n in g[:10]]}") + f"; poprzedni plik: {backup}")


def bucket(t, unit):
    if unit == "M":
        d = dt.datetime.fromtimestamp(t, dt.timezone.utc)
        return int(dt.datetime(d.year, d.month, 1, tzinfo=dt.timezone.utc).timestamp())
    if unit == "W":
        monday = 4 * 86400
        return (t - monday) // (7 * 86400) * (7 * 86400) + monday
    size = 86400 if unit == "D" else int(unit) * 60
    return t // size * size


def resample(m5, unit):
    out = {}
    for t in sorted(m5):
        o, h, l, c = m5[t]
        b = bucket(t, unit)
        if b not in out:
            out[b] = [o, h, l, c, 1]
        else:
            x = out[b]
            x[1], x[2], x[3], x[4] = max(x[1], h), min(x[2], l), c, x[4] + 1
    return out


def compare(export, unit, m5_path=TARGET):
    tv = load(export)
    built = resample(load(m5_path), unit)
    full = {"D": 288, "W": 2016}.get(unit)
    common = sorted(set(tv) & set(built))
    # the newest candle of the M5 file may be unfinished; compare only buckets the file covers completely
    if full:
        common = [t for t in common if built[t][4] == full]
    elif unit != "M":
        need = int(unit) * 60 // M5
        common = [t for t in common if built[t][4] == need]
    diff = [t for t in common if not same(tuple(built[t][:4]), tv[t])]
    missing = sorted(set(tv) - set(built))
    print(f"{export} vs złożone z M5 ({unit}): wspólnych pełnych świec {len(common)}"
          + (f" ({ts(common[0])} → {ts(common[-1])})" if common else "")
          + f", różnych: {len(diff)}, w eksporcie bez M5: {len(missing)}")
    for t in diff[:5]:
        print(f"   {ts(t)}: z M5 {tuple(round(x, 2) for x in built[t][:4])} vs TV {tv[t]}")


if __name__ == "__main__":
    cmd, *args = sys.argv[1:]
    if cmd == "check":
        check(args)
    elif cmd == "merge":
        merge(args)
    elif cmd == "compare":
        compare(*args)
    else:
        raise SystemExit(__doc__)
