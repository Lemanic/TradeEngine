# Plan „strefa 30–40k, przetrwanie 20k” z docs/momentum-accumulation-research.md (część 3.11).
# Uruchom: cd scripts/accumulation && python3 zone_plan.py [miesiące spadku 50k → 20k, domyślnie 3.5]
"""The floor budget with two floors instead of one:

- survival floor (20k): what the account must survive — the loss there is capped at (1 − keep) of the deposits and
  every buy is priced by how much it would lose by then, so liquidation always sits below it;
- target floor (30k): where the budget should be spent by — the levels are counted down to it, not to 20k, so the
  buying is spread over 50k → 30k, the zone the bottom is expected in.

Plus an optional base position (core) bought on the first signal. 500 USD at 50k, +500 USD at 35k. Same model as
topup_scenarios.py: a buy signal at every 2.5% step, funding on the whole position, no fees.
"""
import math
import sys

sys.argv = sys.argv[:2]
from topup_scenarios import DAYS, FUNDING_APR, MM, STEP, Account, levels  # noqa: E402

START, DEPOSIT_AT, DEPOSIT = 50_000, 35_000, 500.0


def steps(a, b):
    return math.log(b / a) / math.log(1 - STEP)


def zone_budget(survival, target, keep, cap):
    def size(a, p, ref):
        if p <= survival:
            return 0.0
        share = min(1.0, steps(ref, p) / steps(ref, target)) if p > target else 1.0
        reserve = a.btc * p * FUNDING_APR / 365 * 30
        room = a.equity(survival) - keep * a.deposited - reserve
        usd = max(0.0, room) * share * p / (p - survival)
        return max(0.0, min(usd, cap * a.equity(p) - a.btc * p))
    return size


def run(size, base, bottom):
    a = Account(500.0)
    path = levels(START, bottom) if bottom >= DEPOSIT_AT else levels(START, DEPOSIT_AT) + levels(DEPOSIT_AT, bottom)[1:]
    ref, first, max_lev = START / (1 - STEP), True, 0.0
    for p in path:
        if a.spent:
            a.cash -= a.btc * p * FUNDING_APR / 365 * DAYS
        if a.btc and a.equity(p) <= MM * a.btc * p:
            return None, p
        if first and base:
            a.buy(base * a.equity(p), p)
        first = False
        usd = size(a, p, ref)
        if usd >= 10:
            a.buy(usd, p)
            ref = p
        if abs(p - DEPOSIT_AT) < 1:
            a.cash += DEPOSIT
            a.deposited += DEPOSIT
        max_lev = max(max_lev, a.btc * p / a.equity(p))
    return a, max_lev


def hold(bottom):
    return 500 / START + (500 / DEPOSIT_AT if bottom <= DEPOSIT_AT else 0)


if __name__ == "__main__":
    bottoms = (40_000, 35_000, 30_000, 25_000, 20_000, 17_000)
    print("500 USD przy 50k, +500 przy 35k; kapitał przy 60k / 100k po dnie; [likwidacja]")
    print("wariant".ljust(44) + "".join(f"{'dno ' + str(b // 1000) + 'k':>22}" for b in bottoms))
    variants = [("dotychczasowy: dno 20k, −50%, 2x", lambda: zone_budget(20_000, 20_000, 0.5, 2), 0)]
    for keep in (0.5, 0.3, 0.2):
        for base in (0, 0.2, 0.3):
            variants.append((f"strefa 50→30k, przetrwanie 20k −{1 - keep:.0%}, baza {base:.0%}",
                             (lambda k=keep: zone_budget(20_000, 30_000, k, 2)), base))
    for name, make, base in variants:
        cells = []
        for b in bottoms:
            a, x = run(make(), base, b)
            cells.append(f"likw. {x / 1000:.1f}k".rjust(22) if a is None else
                         f"{a.equity(60_000):,.0f}/{a.equity(100_000):,.0f} [{a.liq() / 1000:.1f}k]".rjust(22))
        print(name.ljust(44) + "".join(cells))
    print("hold spot".ljust(44) + "".join(f"{hold(b) * 60_000:,.0f}/{hold(b) * 100_000:,.0f}".rjust(22) for b in bottoms))
