# Siatka parametrów z docs/momentum-accumulation-research.md („Parametry: strata na dnie × limit lewara”).
# Uruchom: python3 scripts/accumulation/parameter_grid.py [miesiące spadku 50k → 20k, domyślnie 3.5]
"""Floor budget (loss allowed at the assumed floor) × leverage cap at purchase, for two plans:

A. 500 USD, assumed floor 25k, no top-up;
B. 500 USD + 500 USD at 35k, assumed floor 20k.

For each: what the position is at the floor, where liquidation sits, how far below the floor that is, and what is left
when the market does something else — bounces early, or breaks the floor. Same model as topup_scenarios.py.
"""
import sys

sys.argv = sys.argv[:2]
from topup_scenarios import Account, floor_budget, levels, run, START  # noqa: E402

KEEPS = (0.50, 0.30, 0.10)          # equity left at the floor: −50%, −70%, −90% of what was deposited
CAPS = (2, 3, 4, 5)


def outcome(size, deposit, bottom):
    a, out = run(size, deposit, size, bottom)
    if "liquidated" in out:
        return None, out["liquidated"]
    return a, None


def cell(size, deposit, bottom):
    a, dead = outcome(size, deposit, bottom)
    return f"likw. {dead / 1000:.1f}k" if dead else f"{a.equity(bottom):,.0f}"


def plan(title, floor, deposit, breaks, bounce):
    print(f"\n=== {title} ===")
    print("strata | limit |   BTC  | śr. cena | kapitał | lewar | likwidacja (pod dnem) | 50k   | 100k  | "
          + " | ".join(f"dno {b // 1000}k" for b in breaks) + f" | zawraca {bounce // 1000}k (50k)")
    for keep in KEEPS:
        for cap in CAPS:
            size = floor_budget(floor, keep, cap)
            a, dead = outcome(size, deposit, floor)
            if dead:
                print(f" −{1 - keep:.0%}  |  {cap}x   | likwidacja przy {dead:,.0f}")
                continue
            eq = a.equity(floor)
            liq = a.liq()
            below = f"{liq:,.0f} ({1 - liq / floor:.0%})" if liq else "brak"
            b, _ = outcome(size, deposit, bounce)
            print(f" −{1 - keep:.0%}  |  {cap}x   | {a.btc:.4f} | {a.spent / a.btc:8,.0f} | {eq:7,.0f} | {a.btc * floor / eq:4.1f}x "
                  f"| {below:>21} | {a.equity(50_000):5,.0f} | {a.equity(100_000):5,.0f} | "
                  + " | ".join(f"{cell(size, deposit, x):>7}" for x in breaks)
                  + f" | {b.equity(50_000):,.0f}")
    btc = 500 / START + (500 / 35_000 if deposit else 0)
    print(f" hold spot: {btc:.4f} BTC | {btc * floor:,.0f} na dnie | 50k {btc * 50_000:,.0f} | 100k {btc * 100_000:,.0f} | "
          + " | ".join(f"{btc * x:,.0f}" for x in breaks))


if __name__ == "__main__":
    plan("A. 500 USD, dno 25k", 25_000, 0, (20_000, 15_000), 35_000)
    plan("B. 500 + 500 przy 35k, dno 20k", 20_000, 500, (16_000, 12_000), 30_000)
