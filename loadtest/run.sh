#!/usr/bin/env bash
# One M7 load run, from the repo root: a fresh stack from empty volumes (3 sale-api, 2 waiting-room), the gateway's
# per-IP rates and bursts raised (loadtest/stack.sh) (every virtual user shares the k6 container's IP; the default
# limits are checked by scripts/check-gateway.sh), the journey (loadtest/journey.js), then the post-run checks
# (loadtest/check-invariants.sh). Then N5 latency at the gateway (loadtest/edge-latency.sh): k6's latency thresholds
# are reported, since on this machine k6 shares the CPU and adds its own delay (loadtest/RESULTS.md); its other
# thresholds (no unexpected answer, no negative stock seen) must hold. Needs Python 3, to read k6's summary. Leaves
# the k6 output in loadtest/out/ (k6.log, summary.json, and every container's CPU and memory in stats.log). Exit
# status: 0 when k6 ran to the end, its other thresholds held, every check passes and the edge latency holds; 1
# otherwise.
# Env: PEAK_VUS (10000), RAMP (60s), HOLD (120s), WARMUP (45s; 0s for a cold start), and the stack's own (SALE_STOCK,
# ADMIT_PER_SEC, ...).
set -uo pipefail
. loadtest/stack.sh

out=loadtest/out
fresh_stack || exit 1
stats_pid="$(sample_stats "$out/stats.log")"
trap 'kill "$stats_pid" 2>/dev/null' EXIT
run_k6 "$out"
k6_status=$?
cat "$out/k6.log"

echo
echo "post-run checks:"
loadtest/check-invariants.sh
checks_status=$?

echo
echo "N5 latency at the gateway:"
loadtest/edge-latency.sh
edge_status=$?

echo
crossed="$(k6_crossed "$out/summary.json")"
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
