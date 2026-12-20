#!/usr/bin/env bash
#
# Synchronizuje dziennik pary ETHBTC z subkonta Hyperliquid i generuje Pine + CSV.
#
#   scripts/pairs/ethbtc.sh             # pobierz nowe fille, przelicz, zapisz do output/pairs/
#   scripts/pairs/ethbtc.sh --copy      # to samo i skopiuj Pine do schowka (pbcopy) do wklejenia na TV
#   scripts/pairs/ethbtc.sh --self-test # testy logiki bez sieci
#
# Adres subkonta czyta z config/pairs.env (ETHBTC_SUBACCOUNT=0x...) — config/ jest poza gitem,
# repo jest publiczne. Wyniki to historia prawdziwego konta, dlatego output/pairs/ tez jest poza gitem.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/scripts/pairs/ethbtc_journal.py"
OUT="$ROOT/output/pairs"

if [ "${1:-}" = "--self-test" ]; then
    exec python3 "$SCRIPT" --self-test
fi

ENV_FILE="$ROOT/config/pairs.env"
[ -f "$ENV_FILE" ] || { echo "Brak $ENV_FILE (ETHBTC_SUBACCOUNT=0x...)" >&2; exit 1; }
# shellcheck disable=SC1090
source "$ENV_FILE"
: "${ETHBTC_SUBACCOUNT:?brak ETHBTC_SUBACCOUNT w $ENV_FILE}"

# python.org na macOS nie widzi systemowych certyfikatow bez tego
export SSL_CERT_FILE="${SSL_CERT_FILE:-/etc/ssl/cert.pem}"
python3 "$SCRIPT" "$ETHBTC_SUBACCOUNT" "$OUT"

if [ "${1:-}" = "--copy" ]; then
    pbcopy < "$OUT/ethbtc.pine"
    echo "Pine skopiowany do schowka — wklej w edytorze Pine na BINANCE:ETHBTC."
fi
