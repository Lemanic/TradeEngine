# Scenariusze z docs/momentum-accumulation-research.md („Start przy 50k z założonym dnem”).
# Uruchom: python3 scripts/accumulation/floor_scenarios.py [miesiące spadku, domyślnie 3.5]
"""Accumulating from 50k down to an assumed floor: how much BTC, what is left at the floor, where liquidation sits.

Price falls from START to FLOOR in steps of STEP (a buy signal at every step), evenly over MONTHS; funding is
charged on the whole position; maintenance margin 1.25% (BTC on Hyperliquid). No sales on the way down.
"""
import sys
START, CAP0, MM, FUNDING_APR, STEP = 50_000, 500.0, 0.0125, 0.1095, 0.025
MONTHS = float(sys.argv[1]) if len(sys.argv) > 1 else 3.5


def run(floor, sizing, budget_left=0.30, bottom=None, wait_months=0):
    bottom = bottom or floor
    prices = []
    p = START
    while p > bottom * 1.0001:
        prices.append(p)
        p *= 1 - STEP
    prices.append(bottom)
    days_per_step = MONTHS * 30.4 / max(1, len(prices) - 1)
    cash, btc, liq_at, spent = CAP0, 0.0, None, 0.0
    risk_used = 0.0
    for i, p in enumerate(prices):
        if i > 0:
            cash -= btc * p * FUNDING_APR / 365 * days_per_step
        equity = cash + btc * p
        if btc > 0 and equity <= MM * btc * p:
            liq_at = p
            break
        left = max(1, len(prices) - i) if bottom == floor else max(1, round(__import__("math").log(floor / p) / __import__("math").log(1 - STEP)) + 1)
        usd = sizing(p, equity, cash, btc, floor, left, budget_left)
        if usd > 0:
            cash -= usd
            spent += usd
            btc += usd / p
    if liq_at is None and wait_months:
        cash -= btc * bottom * FUNDING_APR / 12 * wait_months
        if cash + btc * bottom <= MM * btc * bottom:
            liq_at = bottom
    equity_floor = cash + btc * bottom
    loan = max(0.0, -cash)
    liq = loan / (btc * (1 - MM)) if btc > 0 and loan > 0 else 0.0
    out = dict(btc=btc, avg=spent / btc if btc else 0, eq=equity_floor, lev=btc * bottom / equity_floor if equity_floor > 0 else float("inf"),
               liq=liq, liq_on_way=liq_at, at50=cash + btc * 50_000, at100=cash + btc * 100_000)
    return out


def current(p, equity, cash, btc, floor, left, _):          # 20% of equity per buy, cap 2x at purchase
    return max(0.0, min(0.20 * equity, 2.0 * equity - btc * p))


def no_leverage(p, equity, cash, btc, floor, left, _):      # 20% of equity per buy, never borrow
    return max(0.0, min(0.20 * equity, cash))


def to_floor(p, equity, cash, btc, floor, left, keep):
    """Loss to the floor (incl. funding still to pay) capped at (1 - keep) of the start capital, spent evenly over
    the levels left. A dollar bought at p loses (p - floor) / p of itself by the floor, so lower buys get bigger."""
    budget = (1 - keep) * CAP0
    used = CAP0 - (cash + btc * floor)                 # what the floor would take from us already
    slice_ = max(0.0, budget - used) / left
    if p <= floor:
        return 0.0
    return slice_ * p / (p - floor)



def to_floor_capped(max_lev):
    """to_floor, but never above max_lev at purchase. Without it the last buy just above the floor explodes:
    (p - floor) is tiny there, so one signal 1% above the floor buys more than the whole start capital."""
    def size(p, equity, cash, btc, floor, left, keep):
        return max(0.0, min(to_floor(p, equity, cash, btc, floor, left, keep), max_lev * equity - btc * p))
    return size


VARIANTS = (("obecny: 20%/zakup, limit 2x", current, 0.3), ("bez lewara: 20%/zakup, limit 1x", no_leverage, 0.3),
            ("budżet do dna: max -70% kapitału", to_floor, 0.30), ("budżet do dna: max -50% kapitału", to_floor, 0.50),
            ("budżet do dna -50%, limit 3x", to_floor_capped(3), 0.50), ("budżet do dna -50%, limit 2x", to_floor_capped(2), 0.50))


def table(title, floor, bottom=None, wait=0):
    print(f"\n=== {title} ===")
    print(f"{'wariant':34} {'BTC':>8} {'śr. cena':>9} {'kapitał na dnie':>15} {'lewar':>7} {'likwidacja':>10} {'przy 50k':>9} {'przy 100k':>9}")
    for name, fn, keep in VARIANTS:
        r = run(floor, fn, keep, bottom, wait)
        if r["liq_on_way"]:
            print(f"{name:34} LIKWIDACJA przy {r['liq_on_way']:,.0f}")
            continue
        liq = f"{r['liq']:,.0f}" if r["liq"] else "brak"
        print(f"{name:34} {r['btc']:8.5f} {r['avg']:9,.0f} {r['eq']:15,.0f} {r['lev']:6.2f}x {liq:>10} {r['at50']:9,.0f} {r['at100']:9,.0f}")


table("dno 25k (−50%), zgodnie z założeniem", 25_000)
table("dno 20k (−60%), zgodnie z założeniem", 20_000)
table("założone dno 25k, a cena zawraca już przy 35k", 25_000, bottom=35_000)
table("założone dno 25k, a cena schodzi do 15k", 25_000, bottom=15_000)
table("dno 25k i 3 miesiące czekania na dnie (funding)", 25_000, wait=3)
print("\nhold 500 USD = 0,01 BTC: przy 25k 250, 20k 200, 15k 150, 50k 500, 100k 1000")
