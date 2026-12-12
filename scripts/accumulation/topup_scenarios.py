# Scenariusze z docs/momentum-accumulation-research.md („Likwidacja przy 30k i dopłata przy 35k”).
# Uruchom: python3 scripts/accumulation/topup_scenarios.py [miesiące spadku, domyślnie 3.5]
"""Accumulate from 50k to 35k so that liquidation sits at 30k, top up at 35k, then keep buying lower.

Cross margin on a BTC perp: the account is liquidated when equity <= maintenance (1.25% of the position), i.e. at
P = loan / (btc * (1 - mm)). A deposit lowers the loan, so it lowers that price — to nothing only once the deposit
covers the whole loan. A buy signal at every 2.5% step, funding on the whole position, no fees, no sales on the way.
"""
import math
import sys

START, MM, FUNDING_APR, STEP = 50_000, 0.0125, 0.1095, 0.025
MONTHS = float(sys.argv[1]) if len(sys.argv) > 1 else 3.5


def levels(top, bottom):
    out, p = [], top
    while p > bottom * 1.0001:
        out.append(p)
        p *= 1 - STEP
    out.append(bottom)
    return out


class Account:
    def __init__(self, cash):
        self.cash, self.btc, self.spent, self.deposited = cash, 0.0, 0.0, cash

    def equity(self, p):
        return self.cash + self.btc * p

    def liq(self):
        loan = -self.cash
        return loan / (self.btc * (1 - MM)) if self.btc > 0 and loan > 0 else 0.0

    def buy(self, usd, p):
        if usd > 0:
            self.cash -= usd
            self.spent += usd
            self.btc += usd / p


# One clock for every run: 50k → 20k takes MONTHS, so a 2.5% step always takes the same number of days.
DAYS = MONTHS * 30.4 / (len(levels(START, 20_000)) - 1)


def steps_to(p, level):
    """Buy levels from p down to `level` the bot assumes — not to the real bottom, which it cannot know."""
    return max(1, round(math.log(level / p) / math.log(1 - STEP)) + 1)


# ── sizing rules: (account, price, levels left in the phase, unused — each rule counts its own) → USD to buy ──

def liq_target(target, plan_to=None):
    """Keep the liquidation price at `target` while buying down to `plan_to` (default: to `target` itself): the room above maintenance at `target`, less the
    funding still to pay until the last level, spread evenly over the levels left. Buying u at p eats
    u * (p - target * (1 - mm)) / p of that room."""
    def size(a, p, left):
        if p <= target:
            return 0.0
        if plan_to and p < plan_to * 0.9999:
            return 0.0
        left = steps_to(p, plan_to or target)
        funding_left = a.btc * p * FUNDING_APR / 365 * DAYS * left
        room = a.cash + a.btc * target * (1 - MM) - funding_left
        return max(0.0, room / left) * p / (p - target * (1 - MM))
    return size


def floor_budget(floor, keep, max_lev=None):
    """Equity at `floor` (less the funding still to pay) never below `keep` of everything deposited so far, spread
    evenly over the levels left — lower buys get bigger. Counts only money already in the account: the 500 USD top-up
    is not known before it comes."""
    def size(a, p, left):
        if p <= floor:
            return 0.0
        left = steps_to(p, floor)
        funding_left = a.btc * p * FUNDING_APR / 365 * DAYS * left
        room = a.equity(floor) - keep * a.deposited - funding_left
        usd = max(0.0, room / left) * p / (p - floor)
        if max_lev is not None:   # without it one signal just above the floor buys several times the capital
            usd = min(usd, max(0.0, max_lev * a.equity(p) - a.btc * p))
        return usd
    return size


def nothing(a, p, left):
    return 0.0


def run(phase1, deposit, phase2, bottom, mid=35_000):
    first, second = levels(START, mid), levels(mid, bottom)[1:] if bottom < mid else []
    a = Account(500.0)
    out = {}
    for prices, size in ((first, phase1), (second, phase2)):
        for i, p in enumerate(prices):
            if a.spent:
                a.cash -= a.btc * p * FUNDING_APR / 365 * DAYS
            if a.btc and a.equity(p) <= MM * a.btc * p:
                out["liquidated"] = p
                return a, out
            a.buy(size(a, p, len(prices) - i), p)
        if prices is first:
            out["at35"] = dict(btc=a.btc, avg=a.spent / a.btc, eq=a.equity(mid), loan=-a.cash, lev=a.btc * mid / a.equity(mid), liq=a.liq())
            a.cash += deposit
            a.deposited += deposit
            out["after"] = dict(eq=a.equity(mid), loan=max(0.0, -a.cash), lev=a.btc * mid / a.equity(mid), liq=a.liq())
    return a, out


def row(name, a, out, bottom):
    if "liquidated" in out:
        print(f"{name:48} LIKWIDACJA przy {out['liquidated']:,.0f}")
        return
    eq = a.equity(bottom)
    liq = f"{a.liq():,.0f}" if a.liq() else "brak"
    print(f"{name:48} {a.btc:8.5f} {a.spent / a.btc:7,.0f} {eq:15,.0f} {a.btc * bottom / eq:6.2f}x {liq:>10} "
          f"{a.equity(50_000):7,.0f} {a.equity(100_000):7,.0f}")


if __name__ == "__main__":
    print(f"50k → 20k w {MONTHS:g} mies. ({DAYS:.1f} dnia na 2,5%), start 500 USD, dopłata 500 USD przy 35k\n")
    a, out = run(liq_target(30_000, 35_000), 500, nothing, 35_000)
    s, d = out["at35"], out["after"]
    print(f"Faza 1, zakupy 50k → 35k, likwidacja celowana na 30k: {s['btc']:.5f} BTC, średnio {s['avg']:,.0f}")
    print(f"  przy 35k przed dopłatą: kapitał {s['eq']:,.0f}, pożyczka {s['loan']:,.0f}, lewar {s['lev']:.2f}x, likwidacja {s['liq']:,.0f}")
    print(f"  po dopłacie 500:        kapitał {d['eq']:,.0f}, pożyczka {d['loan']:,.0f}, lewar {d['lev']:.2f}x, likwidacja {d['liq']:,.0f}")
    print(f"  likwidacja na 0 wymagałaby dopłaty całej pożyczki: {s['loan']:,.0f} USD")
    print(f"  gdy cena zawraca z 35k: przy 50k {a.equity(50_000):,.0f}, przy 100k {a.equity(100_000):,.0f} (hold 1000 USD: 1 214 / 2 429)")
    for bottom in (30_000, 25_000, 20_000, 15_000):
        print(f"\n=== dno {bottom:,} ===")
        print(f"{'wariant':48} {'BTC':>8} {'śr.':>7} {'kapitał na dnie':>15} {'lewar':>7} {'likwidacja':>10} {'50k':>7} {'100k':>7}")
        for name, phase1, dep, phase2 in (
                ("dopłata, potem bot nic nie kupuje", liq_target(30_000, 35_000), 500, nothing),
                ("dopłata, potem bot kupuje z likwidacją na 20k", liq_target(30_000, 35_000), 500, liq_target(20_000)),
                ("bez dopłaty (likwidacja 30k)", liq_target(30_000, 35_000), 0, nothing),
                ("budżet do dna 25k −50%, ta sama dopłata", floor_budget(25_000, 0.5), 500, floor_budget(25_000, 0.5)),
                ("budżet do dna 20k −50%, ta sama dopłata", floor_budget(20_000, 0.5), 500, floor_budget(20_000, 0.5)),
                ("budżet do dna 20k −50%, limit 3x, dopłata", floor_budget(20_000, 0.5, 3), 500, floor_budget(20_000, 0.5, 3)),
                ("budżet do dna 20k −50%, limit 2x, dopłata", floor_budget(20_000, 0.5, 2), 500, floor_budget(20_000, 0.5, 2))):
            a, out = run(phase1, dep, phase2, bottom)
            row(name, a, out, bottom)
        btc = 500 / START + 500 / 35_000
        print(f"{'hold spot: 500 przy 50k + 500 przy 35k':48} {btc:8.5f} {1000 / btc:7,.0f} {btc * bottom:15,.0f} {'1,00x':>7} {'brak':>10} "
              f"{btc * 50_000:7,.0f} {btc * 100_000:7,.0f}")
