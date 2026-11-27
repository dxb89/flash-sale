# Shared by loadtest/run.sh and loadtest/chaos.sh (sourced, not run): a fresh stack for a load run, and the k6 journey.

# Every virtual user shares the k6 container's IP: raise the gateway's per-IP limits for the run (ADR 0007).
export GATEWAY_RATE_QUEUE=100000r/s GATEWAY_RATE_RESERVE=100000r/s GATEWAY_RATE_SALE=100000r/s
export GATEWAY_BURST_QUEUE=100000 GATEWAY_BURST_RESERVE=100000 GATEWAY_BURST_SALE=100000
sale_apis=3 waiting_rooms=2 order_services=2 # SPEC.md, Docker Compose spec

# A fresh stack from empty volumes, scaled, waiting until every service is healthy. Returns 1 if it isn't.
fresh_stack() {
  docker compose down -v --remove-orphans >/dev/null 2>&1
  docker compose up --build -d --scale sale-api=$sale_apis --scale waiting-room=$waiting_rooms \
    --scale order-service=$order_services >/dev/null || return 1
  wait_healthy
}

# Waits up to 5 minutes for every replica of the services to report healthy. Returns 1 if they don't.
wait_healthy() {
  local want=$((sale_apis + waiting_rooms + order_services + 3)) healthy # and the gateway, prometheus and grafana
  for i in $(seq 1 100); do
    healthy="$(docker compose ps --format '{{.Service}} {{.Health}}' \
      | grep -cE '^(sale-api|waiting-room|order-service|gateway|prometheus|grafana) healthy')"
    [ "$healthy" = "$want" ] && return 0
    sleep 3
  done
  echo "the stack did not become healthy ($healthy of $want)"
  return 1
}

# Records every container's CPU and memory every 5 s into $1 until stopped; prints the sampler's pid.
sample_stats() {
  while sleep 5; do
    docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' 2>/dev/null \
      | sed "s/^/$(date -u +%H:%M:%S) /"
  done > "$1" &
  echo $!
}

# Prints each threshold k6 crossed in its summary $1, one per line: "latency <metric> <rule>" for a latency
# threshold, "other <metric> <rule>" for the rest. In k6's exported summary a threshold maps to true when crossed.
# Returns non-zero when the summary can't be read. Needs Python 3.
k6_crossed() {
  python3 -I -c '
import json, sys
metrics = json.load(open(sys.argv[1]))["metrics"]
for name, metric in metrics.items():
    for expr, crossed in metric.get("thresholds", {}).items():
        if crossed:
            print(("latency " if name.startswith("http_req_duration") else "other ") + name + " " + expr)
' "$1"
}

# Runs the journey in k6 (the Compose service under the loadtest profile) and leaves its log and summary in $1.
# Returns k6's exit status.
run_k6() {
  local out="$1" name="k6-run-$$" status
  mkdir -p "$out"
  rm -f "$out/summary.json" # so a failed copy can't leave the last run's to be judged
  # --no-deps: the stack is up; letting run start k6's dependencies would recreate them, unscaled, whenever the
  # Compose file changed since fresh_stack.
  docker compose --profile loadtest run --no-deps --name "$name" k6 run --summary-export=/tmp/summary.json \
    /loadtest/journey.js > "$out/k6.log" 2>&1
  status=$?
  docker cp "$name:/tmp/summary.json" "$out/summary.json" >/dev/null 2>&1
  docker rm "$name" >/dev/null 2>&1
  return "$status"
}
