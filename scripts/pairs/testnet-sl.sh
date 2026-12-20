#!/usr/bin/env bash
# SL pary na TESTNECIE Hyperliquid z terminala zamiast Telegrama: ten sam kod stopu, komend /sl i zamykania co
# w aplikacji, ceny z testnetu. Klucz agenta i konto: config/hl-testnet.env (git-ignored):
#   HL_TESTNET_AGENT_KEY=0x…   klucz portfela API z testnetu (nigdy z prawdziwego konta)
#   HL_TESTNET_MASTER=0x…      konto, które go zatwierdziło i na którym stoi para
# Użycie:  scripts/pairs/testnet-sl.sh               — stop zamyka parę zleceniami
#          scripts/pairs/testnet-sl.sh --alert-only  — tylko alert, jak etap 0
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ ! -f config/hl-testnet.env ]]; then
  echo "Brak config/hl-testnet.env (HL_TESTNET_AGENT_KEY, HL_TESTNET_MASTER)." >&2
  exit 1
fi
MVN=./mvnw; [[ -x "$MVN" ]] || MVN=mvn
CP=target/testnet-sl.classpath
echo "Kompiluję…"
"$MVN" -q test-compile
"$MVN" -q dependency:build-classpath -Dmdep.outputFile="$CP" -Dmdep.includeScope=test >/dev/null
exec java -cp "target/classes:target/test-classes:$(cat "$CP")" pl.tradeengine.tools.TestnetPairStopConsole "$@"
