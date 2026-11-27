#!/usr/bin/env bash
# M8 chaos run (SPEC.md, M8), from the repo root. A fresh stack and the k6 journey (loadtest/stack.sh) at the design
# target's stock, admitting slowly so units keep selling all through the run (SALE_STOCK=10000, ADMIT_PER_SEC=50;
# decided by the user). While the users reserve and pay, one action at a time:
#   1. restart redis;
#   2. kill one sale-api replica, then start it again (as an orchestrator replaces a dead one);
#   3. pause postgres for 30 s.
# Each action is marked on the Grafana dashboard (an annotation tagged chaos). Once the stack has recovered from it,
# the stock invariant is checked from one atomic Redis read, while the run goes on. After the run, every post-run
# check (loadtest/check-invariants.sh; the measured reservation order reported, not judged, since every action stops
# users for a while: decided by the user). Unexpected answers during an action are expected (stock decisions fail
# closed); k6's thresholds are reported, not judged, except that no user may see a negative stock. Leaves the k6
# output in loadtest/out-chaos/, a timeline in its chaos.log, and every container's CPU and memory every 5 s in its
# stats.log. Exit status: 0 when the invariant held after every action and every post-run check passes; 1 otherwise.
set -uo pipefail
export SALE_STOCK="${SALE_STOCK:-10000}" ADMIT_PER_SEC="${ADMIT_PER_SEC:-50}"
. loadtest/stack.sh

out=loadtest/out-chaos
mkdir -p "$out"
log="$out/chaos.log"
: > "$log"
failed=0
say() { echo "$(date -u +%H:%M:%S) $*" | tee -a "$log"; }

# A mark on the dashboard, with the admin login Grafana runs with (its own GF_SECURITY_ADMIN_PASSWORD).
annotate() {
  local password
  password="$(docker compose exec -T grafana printenv GF_SECURITY_ADMIN_PASSWORD | tr -d '\r')"
  docker compose exec -T grafana wget -q -O /dev/null \
    --header "Content-Type: application/json" \
    --header "Authorization: Basic $(printf 'admin:%s' "$password" | base64)" \
    --post-data "{\"tags\":[\"chaos\"],\"text\":\"$1\"}" http://127.0.0.1:3000/api/annotations \
    || { say "NO   could not mark the dashboard: $1"; failed=1; }
}

# stock + active holds + paid = SALE_STOCK and stock >= 0, read in one atomic step (a reserve or payment in flight is
# never counted half), while the run goes on.
check_stock() {
  local read stock holds paid
  read="$(docker compose exec -T redis redis-cli --raw EVAL \
    "return {redis.call('GET', KEYS[1]), redis.call('ZCARD', KEYS[2]), redis.call('GET', KEYS[3]) or '0'}" \
    3 sale:stock sale:holds sale:paid-count | tr -d '\r')"
  stock="$(sed -n 1p <<< "$read")" holds="$(sed -n 2p <<< "$read")" paid="$(sed -n 3p <<< "$read")"
  if [ -n "$stock" ] && [ "$stock" -ge 0 ] && [ $((stock + holds + paid)) = "$SALE_STOCK" ]; then
    say "yes  after $1: stock $stock + holds $holds + paid $paid = $SALE_STOCK"
  else
    say "NO   after $1: stock '$stock' + holds '$holds' + paid '$paid', want $SALE_STOCK"
    failed=1
  fi
}

# Waits until every replica reports healthy again, up to 5 minutes.
recover() {
  local start=$SECONDS
  wait_healthy >/dev/null || { say "NO   the stack did not recover from $1"; failed=1; return; }
  say "     recovered from $1 in $((SECONDS - start)) s"
}

fresh_stack || exit 1
say "stack up: SALE_STOCK=$SALE_STOCK ADMIT_PER_SEC=$ADMIT_PER_SEC"
stats_pid="$(sample_stats "$out/stats.log")"
trap 'kill "$stats_pid" 2>/dev/null' EXIT
run_k6 "$out" &
k6_pid=$!
warmup="${WARMUP:-45s}"
case "$warmup" in
  *m) warmup_s=$(( ${warmup%m} * 60 )) ;;
  *s) warmup_s="${warmup%s}" ;;
  *) echo "WARMUP must be in s or m (got $warmup)"; exit 1 ;;
esac
sleep $((warmup_s + 5 + 40)) # the users have been reserving for 40 s

say "chaos 1: restart redis"
annotate "restart redis"
docker compose restart redis >/dev/null 2>&1
recover "the redis restart"
check_stock "the redis restart"

sleep 20
victim="$(docker compose ps -q sale-api | head -1)"
say "chaos 2: kill sale-api ${victim:0:12}"
annotate "kill one sale-api replica"
docker kill "$victim" >/dev/null
sleep 20 # two replicas carry the load meanwhile
say "     starting it again"
annotate "start the killed sale-api replica"
docker start "$victim" >/dev/null
recover "the killed sale-api"
check_stock "the killed sale-api"

sleep 20
say "chaos 3: pause postgres for 30 s"
annotate "pause postgres (30 s)"
docker compose pause postgres >/dev/null
sleep 30
docker compose unpause postgres >/dev/null
annotate "unpause postgres"
recover "the postgres pause"
check_stock "the postgres pause"

say "waiting for the run to end"
wait "$k6_pid"
k6_status=$?
say "k6 exit $k6_status (latency and unexpected answers reported, not judged: see $out/k6.log)"
# The stock every user saw on GET /sale between the atomic checks: never negative (the journey's stock_seen).
if crossed="$(k6_crossed "$out/summary.json")"; then
  if grep -q '^other stock_seen' <<< "$crossed"; then say "NO   a user saw a negative stock"; failed=1
  else say "yes  no user saw a negative stock"; fi
else
  say "NO   could not read k6's summary"; failed=1
fi

# A reserve whose replica was killed may have lost its event: the reconciler records it after two passes (60 s).
sleep 70
say "post-run checks:"
MEASURED_ORDER=report loadtest/check-invariants.sh 2>&1 | tee -a "$log"
[ "${PIPESTATUS[0]}" = 0 ] || failed=1

say "$([ "$failed" = 0 ] && echo "chaos run passed" || echo "chaos run FAILED")"
exit "$failed"
