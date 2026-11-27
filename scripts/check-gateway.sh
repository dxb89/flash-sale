#!/usr/bin/env bash
# M6 Check, from the host through the gateway on :8080 (SPEC.md, M6): an unauthenticated reserve gets 401 at the
# gateway, and an admitted user can reserve and pay. Also checks what the edge promises: the sale page, the 1 s cache
# on GET /sale, per-IP rate limiting, unrouted internal paths, and that only the gateway (and Grafana, from M8)
# publishes a host port.
# Run from the repo root on a running stack with fresh stock. Exit status: 0 when every check passes, 1 otherwise.
set -uo pipefail

base="${GATEWAY_URL:-http://localhost:8080}"
failed=0
check() { if [ "$2" = "$3" ]; then echo "yes  $1"; else echo "NO   $1 (got $2, want $3)"; failed=1; fi; }
status() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
field() { sed -n "s/.*\"$1\":\"\([^\"]*\)\".*/\1/p"; }

check "the sale page is served" "$(status "$base/")" 200
check "GET /sale answers" "$(status "$base/sale")" 200
sleep 2.1 # nginx counts the 1 s validity in whole seconds: an entry serves for up to 2 s
first="$(curl -s -o /dev/null -D - "$base/sale" | tr -d '\r' | sed -n 's/^X-Cache: //Ip' | sed 's/EXPIRED/MISS/')"
second="$(curl -s -o /dev/null -D - "$base/sale" | tr -d '\r' | sed -n 's/^X-Cache: //Ip')"
check "GET /sale is fetched once, then cached" "$first/$second" "MISS/HIT"
busted="$(curl -s -o /dev/null -D - "$base/sale?bust=$RANDOM" | tr -d '\r' | sed -n 's/^X-Cache: //Ip')"  # gitleaks:allow (a header name, not a key)
check "a query string does not bypass the cache" "$busted" HIT

check "reserve without a token: 401 at the gateway" "$(status -X POST -H 'Idempotency-Key: k' "$base/sale/reserve")" 401
check "the 401 is JSON" "$(curl -s -X POST "$base/sale/reserve")" '{"error":"invalid_token"}'
check "pay without a token: 401" "$(status -X POST "$base/sale/pay")" 401
check "a forged token: 401" "$(status -X POST -H 'Authorization: Bearer forged.token' -H 'Idempotency-Key: k' \
  "$base/sale/reserve")" 401
queue_only="$(curl -s -X POST -H "X-User-Id: gw-queue-$(date +%s%N)" "$base/queue/join" | field token)"
check "a queue token is refused as an access token: 401" "$(status -X POST -H "Authorization: Bearer $queue_only" \
  -H 'Idempotency-Key: k' "$base/sale/reserve")" 401
check "internal verify is not routed" "$(status "$base/internal/verify")" 404
check "the payment webhook is not routed" "$(status -X POST "$base/webhooks/payment")" 404
check "actuator is not routed" "$(status "$base/actuator/health")" 404

# An admitted user reserves and pays. A payment can be declined (PAYMENT_FAILURE_RATE): then the next user tries.
paid=""
for attempt in 1 2 3 4 5; do
  user="gw-check-$(date +%s%N)-$attempt"
  queue="$(curl -s -X POST -H "X-User-Id: $user" "$base/queue/join" | field token)"
  access=""
  for i in $(seq 1 40); do
    access="$(curl -s -H "Authorization: Bearer $queue" "$base/queue/status" | field accessToken)"
    [ -n "$access" ] && break
    sleep 0.5
  done
  [ -z "$access" ] && { echo "NO   $user was not admitted within 20 s"; failed=1; break; }
  code="$(status -X POST -H "Authorization: Bearer $access" -H "Idempotency-Key: $user" "$base/sale/reserve")"
  [ "$code" = 201 ] || { echo "NO   reserve for $user answered $code"; failed=1; break; }
  for i in $(seq 1 30); do
    code="$(status -X POST -H "Authorization: Bearer $access" "$base/sale/pay")"
    [ "$code" != 202 ] && break
    sleep 1
  done
  if [ "$code" = 200 ]; then paid="$user"; break; fi
  echo "     payment for $user answered $code; trying another user"
done
check "an admitted user reserved and paid through the gateway" "${paid:+paid}" paid

# Rate limiting: 60 joins at once from one IP exceed the default 5 r/s with a burst of 20. Run with the default
# GATEWAY_RATE_QUEUE and GATEWAY_BURST_QUEUE: the load test's raised ones let them all through.
limited="$(for i in $(seq 1 60); do curl -s -o /dev/null -w '%{http_code}\n' -X POST -H "X-User-Id: burst-$i" \
  "$base/queue/join" & done; wait)"
check "a burst from one IP is rate limited (some 429)" "$(echo "$limited" | grep -c 429 | sed 's/^[1-9][0-9]*$/some/')" some

published="$(docker compose ps --format '{{.Service}} {{.Ports}}' | grep -- '->' | awk '{print $1}' | sort -u \
  | tr '\n' ' ' | sed 's/ $//')"
check "only the gateway and Grafana publish a host port" "$published" "gateway grafana"

exit "$failed"
