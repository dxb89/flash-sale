#!/usr/bin/env bash
# M5 Check: after a reserve and pay run, Postgres must match Redis exactly (SPEC.md, M5).
# Compares reservation id sets on the running Compose stack: paid reservations with sale:paid:*, reserved rows with
# sale:holds, orders with paid reservations, and (with --events) that every reservation.created on the topic has a
# row. A row may have no created event: the reconciler records a reservation whose event was lost (a replica killed
# before the broker confirmed it); those are counted, not failed.
# Also checks stock + active holds + paid = SALE_STOCK. Run from the repo root once the consumer has caught up.
# Exit status: 0 when everything matches, 1 otherwise.
set -euo pipefail

sale_stock="${SALE_STOCK:-100}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

redis() { docker compose exec -T redis sh -c "$1"; }
psql_ids() { docker compose exec -T postgres psql -U flashsale -d flashsale -tAc "$1" | grep . | sort || true; }
failed=0
# check <label> <condition result 0|1>: prints the label and yes or NO, and remembers any NO.
check() { if [ "$2" -eq 0 ]; then echo "$1 yes"; else echo "$1 NO"; failed=1; fi; }
same() { cmp -s "$1" "$2" && echo 0 || echo 1; }

redis 'for k in $(redis-cli --scan --pattern "sale:paid:*"); do redis-cli GET "$k"; done' | grep . | sort \
  > "$work/redis-paid" || true
redis 'redis-cli ZRANGE sale:holds 0 -1' | grep . | cut -d: -f1 | sort > "$work/redis-held" || true
psql_ids "SELECT id FROM reservation WHERE status = 'paid'" > "$work/pg-paid"
psql_ids "SELECT id FROM reservation WHERE status = 'reserved'" > "$work/pg-held"
psql_ids "SELECT reservation_id FROM orders" > "$work/pg-orders"
stock="$(redis 'redis-cli GET sale:stock' | tr -d '\r')"
held="$(wc -l < "$work/redis-held")"
paid="$(wc -l < "$work/redis-paid")"

echo "redis:    stock $stock, holds $held, paid $paid"
echo "postgres: reserved $(wc -l < "$work/pg-held"), paid $(wc -l < "$work/pg-paid")," \
  "orders $(wc -l < "$work/pg-orders")"
total=$((stock + held + paid))
check "stock + holds + paid = sale stock ($sale_stock):" "$([ "$total" -eq "$sale_stock" ] && echo 0 || echo 1)"
paid_count="$(redis 'redis-cli GET sale:paid-count' | tr -d '\r')"
check "sale:paid-count = paid users ($paid_count):" "$([ "${paid_count:-0}" -eq "$paid" ] && echo 0 || echo 1)"
check "paid reservations match sale:paid:      " "$(same "$work/redis-paid" "$work/pg-paid")"
check "reserved rows match sale:holds:         " "$(same "$work/redis-held" "$work/pg-held")"
check "orders match paid reservations:         " "$(same "$work/pg-paid" "$work/pg-orders")"

if [ "${1:-}" = "--events" ]; then
  docker compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
      --topic flash-sale.orders --from-beginning --timeout-ms 8000 2>/dev/null \
    | sed -n 's/.*"type":"reservation.created","userId":"[^"]*","reservationId":"\([^"]*\)".*/\1/p' | sort -u \
    > "$work/created"
  psql_ids "SELECT id FROM reservation" > "$work/pg-all"
  check "every created reservation has one row:  " "$(comm -23 "$work/created" "$work/pg-all" | grep -c . || true)"
  echo "rows the reconciler recorded without an event: $(comm -13 "$work/created" "$work/pg-all" | grep -c . || true)"
fi

exit "$failed"
