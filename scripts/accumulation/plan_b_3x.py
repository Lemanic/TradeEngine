# Wybrany plan z docs/momentum-accumulation-research.md („Plan B, limit 3x — scenariusze”).
# Uruchom: cd scripts/accumulation && python3 plan_b_3x.py [miesiące spadku 50k → 20k, domyślnie 3.5]
"""Plan B with a 3x cap: 500 USD now, 500 USD at 35k, assumed floor 20k, loss at the floor −50%.

For every bottom from 35k down to 12k: the position at the bottom, the liquidation price, what is left at the bottom
and after a return to 50k / 100k — without a stop and with a stop that closes everything at 18k (10% under the floor).
Same model as topup_scenarios.py; a stop fills exactly at its level (no slippage).
"""
import sys

sys.argv = sys.argv[:2]
from topup_scenarios import DAYS, FUNDING_APR, MM, START, Account, floor_budget, levels  # noqa: E402

FLOOR, STOP, MID, DEPOSIT = 20_000, 18_000, 35_000, 500.0
SIZE = floor_budget(FLOOR, 0.5, 3)
HOLD_BTC = 500 / START + 500 / MID


def run(bottom, stop=None):
    """Walks 50k → bottom. Returns (account, None) or (cash after the exit, 'stop'|'likwidacja', price)."""
    a = Account(500.0)
    prices = levels(START, MID) + (levels(MID, bottom)[1:] if bottom < MID else [])
    max_lev = 0.0
    for p in prices:
        if a.spent:
            a.cash -= a.btc * p * FUNDING_APR / 365 * DAYS
        if stop and p <= stop and a.btc:
            # the stop sits between the previous level and this one; it fills at the stop price
            return a.cash + a.btc * stop, "stop", stop, max_lev
        if a.btc and a.equity(p) <= MM * a.btc * p:
            return 0.0, "likwidacja", a.liq(), max_lev
        a.buy(SIZE(a, p, 1), p)
        if p == MID:
            a.cash += DEPOSIT
            a.deposited += DEPOSIT
        if a.btc:
            max_lev = max(max_lev, a.btc * p / a.equity(p))
    return a, None, bottom, max_lev


if __name__ == "__main__":
    print("Plan B, limit 3x: 500 USD + 500 przy 35k, dno 20k, strata na dnie −50%")
    print(f"{'dno':>6} | {'BTC':>6} | {'średnia':>7} | {'lewar':>5} | {'likw.':>6} | {'na dnie':>7} | {'→50k':>6} | {'→100k':>6} "
          f"| {'ze stopem 18k':>22} | hold: dno / 50k / 100k")
    for bottom in (35_000, 30_000, 25_000, 22_000, 20_000, 18_000, 16_000, 14_000, 12_000):
        hold = f"{HOLD_BTC * bottom:,.0f} / {HOLD_BTC * 50_000:,.0f} / {HOLD_BTC * 100_000:,.0f}"
        a, exit_, price, lev = run(bottom)
        s_cash, s_exit, s_price, _ = run(bottom, STOP)
        with_stop = "bez zmian (stop nietknięty)" if s_exit is None else f"zamknięte przy 18k: {s_cash:,.0f} USD"
        if exit_:
            print(f"{bottom:6,} | {'—':>6} | {'—':>7} | {lev:4.1f}x | {price:6,.0f} | {'0':>7} | {'0':>6} | {'0':>6} "
                  f"| {with_stop:>22} | {hold}")
            continue
        print(f"{bottom:6,} | {a.btc:.4f} | {a.spent / a.btc:7,.0f} | {a.btc * bottom / a.equity(bottom):4.1f}x | "
              f"{a.liq():6,.0f} | {a.equity(bottom):7,.0f} | {a.equity(50_000):6,.0f} | {a.equity(100_000):6,.0f} "
              f"| {with_stop:>22} | {hold}")
