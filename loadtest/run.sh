#!/usr/bin/env bash
# One M7 load run, from the repo root: a fresh stack from empty volumes (3 sale-api, 2 waiting-room), the gateway's
# per-IP rates and bursts raised (every virtual user shares the k6 container's IP; the default limits are checked by
# scripts/check-gateway.sh), the journey (loadtest/journey.js), then the post-run checks (loadtest/check-invariants.sh).
# Then N5 latency at the gateway (loadtest/edge-latency.sh): k6's latency thresholds are reported, since on this
# machine k6 shares the CPU and adds its own delay (loadtest/RESULTS.md); its other thresholds (no unexpected
# answer, no negative stock seen) must hold. Needs Python 3, to read k6's summary. Leaves the k6 output in
# loadtest/out/ (k6.log, summary.json). Exit status: 0 when k6 ran to the end, its other thresholds held, every check
# passes and the edge latency holds; 1 otherwise.
# Env: PEAK_VUS (10000), RAMP (60s), HOLD (120s), WARMUP (45s; 0s for a cold start), and the stack's own
# (SALE_STOCK, ADMIT_PER_SEC, ...).
set -uo pipefail

export GATEWAY_RATE_QUEUE=100000r/s GATEWAY_RATE_RESERVE=100000r/s GATEWAY_RATE_SALE=100000r/s
export GATEWAY_BURST_QUEUE=100000 GATEWAY_BURST_RESERVE=100000 GATEWAY_BURST_SALE=100000
out=loadtest/out
mkdir -p "$out"
rm -f "$out/summary.json" # so a failed copy can't leave the last run's to be judged

docker compose down -v --remove-orphans >/dev/null 2>&1
sale_apis=3 waiting_rooms=2
docker compose up --build -d --scale sale-api=$sale_apis --scale waiting-room=$waiting_rooms >/dev/null || exit 1
want=$((sale_apis + waiting_rooms + 2)) # and order-service and the gateway
for i in $(seq 1 100); do
  healthy="$(docker compose ps --format '{{.Service}} {{.Health}}' \
    | grep -cE '^(sale-api|waiting-room|order-service|gateway) healthy')"
  [ "$healthy" = "$want" ] && break
  sleep 3
done
[ "$healthy" = "$want" ] || { echo "the stack did not become healthy"; exit 1; }

name="k6-run-$$"
docker compose --profile loadtest run --name "$name" k6 run --summary-export=/tmp/summary.json \
  /loadtest/journey.js 2>&1 | tee "$out/k6.log"
k6_status="${PIPESTATUS[0]}"
docker cp "$name:/tmp/summary.json" "$out/summary.json" >/dev/null
docker rm "$name" >/dev/null

echo
echo "post-run checks:"
loadtest/check-invariants.sh
checks_status=$?

echo
echo "N5 latency at the gateway:"
loadtest/edge-latency.sh
edge_status=$?

echo
# In k6's exported summary a threshold maps to true when it was crossed.
crossed="$(python3 -I -c '
import json, sys
metrics = json.load(open(sys.argv[1]))["metrics"]
for name, metric in metrics.items():
    for expr, crossed in metric.get("thresholds", {}).items():
        if crossed:
            print(("latency " if name.startswith("http_req_duration") else "other ") + name + " " + expr)
' "$out/summary.json")"
parsed=$?
case "$k6_status" in
  0|99) ;;
  *) echo "k6 did not finish (exit $k6_status)" ;;
esac
echo "k6 latency thresholds (the client's view): $(grep -c '^latency' <<< "$crossed") crossed"
grep '^other' <<< "$crossed" | sed 's/^other /NO   k6 threshold crossed: /'
[ "$parsed" = 0 ] || echo "NO   could not read k6's summary ($out/summary.json)"
{ [ "$k6_status" = 0 ] || [ "$k6_status" = 99 ]; } && [ "$parsed" = 0 ] && ! grep -q '^other' <<< "$crossed" \
  && [ "$checks_status" = 0 ] && [ "$edge_status" = 0 ]
