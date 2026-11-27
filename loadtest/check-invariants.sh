#!/usr/bin/env bash
# M7 post-run checks (SPEC.md, M7), against Redis and Postgres after a load run, from the repo root:
# - paid orders never exceed SALE_STOCK (Postgres orders, Redis sale:paid-count);
# - stock is never negative, and stock + active holds + paid = SALE_STOCK (CLAUDE.md, Invariant 1);
# - no user has two reservations at once, or pays twice (Invariant 4: a user may reserve again after a release);
# - queue order (CLAUDE.md, Invariant 3). Exact: every user got one position, 1 to wr:seq with none skipped or
#   repeated, the admitted cursor never passed the last one, and every reservation belongs to an admitted user.
#   Measured: over each user's first reservation (a user who reserves again after a declined payment or an expired
#   hold is not out of turn), the first SALE_STOCK of them: a user ahead in the queue may reserve after one behind
#   only by the delay of polling for admission, at most 3 s of admissions (3 x ADMIT_PER_SEC positions); the largest
#   such distance is reported. With MEASURED_ORDER=report (the chaos run, where every outage stops users for seconds
#   to minutes) it is reported but doesn't fail; the exact checks still do.
# The journey also checks every stock it saw on GET /sale was >= 0 (its stock_seen threshold, which run.sh and
# chaos.sh enforce).
# The DLQ is empty (SPEC.md, acceptance: no event failed to apply). Then runs scripts/check-record.sh --events, so
# Redis and Postgres agree, once the consumer has caught up.
# SALE_STOCK, ADMIT_PER_SEC and HOLD_TTL_S are read from the running services. Exit status: 0 when every check
# passes, 1 otherwise.
set -uo pipefail
export LC_ALL=C # sort and join must agree on the order of user ids

failed=0
check() { if [ "$2" = "$3" ]; then echo "yes  $1"; else echo "NO   $1 (got $2, want $3)"; failed=1; fi; }
redis() { docker compose exec -T redis sh -c "$1" | tr -d '\r'; }
psql() { docker compose exec -T postgres psql -U flashsale -d flashsale -tAF ' ' -c "$1" | grep . || true; }
setting() { docker compose exec -T "$1" printenv "$2" | tr -d '\r'; }
by_user() { sort -t $'\t' -k1,1; } # the order join reads its key in
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

sale_stock="$(setting sale-api SALE_STOCK)"
hold_ttl_s="$(setting sale-api HOLD_TTL_S)"
admit_per_sec="$(setting waiting-room ADMIT_PER_SEC)"
[ -n "$sale_stock" ] && [ -n "$hold_ttl_s" ] && [ -n "$admit_per_sec" ] \
  || { echo "NO   could not read the settings from sale-api and waiting-room (is the stack up?)"; exit 1; }

# Paid never past the stock.
orders="$(psql "SELECT count(*) FROM orders")"
paid_count="$(redis 'redis-cli GET sale:paid-count')"
check "paid orders in Postgres <= SALE_STOCK ($orders)" "$([ "${orders:-0}" -le "$sale_stock" ] && echo yes)" yes
check "paid count in Redis <= SALE_STOCK (${paid_count:-0})" \
  "$([ "${paid_count:-0}" -le "$sale_stock" ] && echo yes)" yes

# Stock.
stock="$(redis 'redis-cli GET sale:stock')"
holds="$(redis 'redis-cli ZCARD sale:holds')"
check "sale:stock >= 0 ($stock)" "$([ "${stock:-0}" -ge 0 ] && echo yes)" yes
check "stock + active holds + paid = SALE_STOCK" "$((stock + holds + ${paid_count:-0}))" "$sale_stock"

# One reservation per user at a time, one payment per user.
check "no user has two active reservations in Postgres" "$(psql "SELECT user_id FROM reservation
  WHERE status IN ('reserved', 'paid') GROUP BY user_id HAVING count(*) > 1" | wc -l)" 0
check "no user has two orders in Postgres" "$(psql "SELECT r.user_id FROM orders o
  JOIN reservation r ON r.id = o.reservation_id GROUP BY r.user_id HAVING count(*) > 1" | wc -l)" 0
redis 'redis-cli ZRANGE sale:holds 0 -1' | grep . | cut -d: -f2- | sort > "$work/held-users"
redis 'redis-cli --scan --pattern "sale:paid:*"' | grep . | sed 's/^sale:paid://' | sort > "$work/paid-users"
check "no user holds two units in Redis" "$(uniq -d "$work/held-users" | wc -l)" 0
check "no user holds a unit besides a paid one" "$(comm -12 "$work/held-users" "$work/paid-users" | wc -l)" 0

# Queue order, exact.
seq="$(redis 'redis-cli GET wr:seq')"
admitted="$(redis 'redis-cli GET wr:admitted')"
redis 'redis-cli HGETALL wr:users' | paste - - | by_user > "$work/positions" # user<TAB>position
check "every user got one position" "$(wc -l < "$work/positions")" "${seq:-0}"
check "positions run 1 to wr:seq, none skipped or repeated" \
  "$(cut -f2 "$work/positions" | sort -n | awk '$1 != NR { bad = 1 } END { print bad ? "no" : "yes" }')" yes
check "the admitted cursor never passed the last position ($admitted <= $seq)" \
  "$([ "${admitted:-0}" -le "${seq:-0}" ] && echo yes)" yes
psql "SELECT DISTINCT user_id FROM reservation" | by_user > "$work/reserving-users"
join -t $'\t' "$work/reserving-users" "$work/positions" > "$work/reserving-positions" # user<TAB>position
check "every reservation's user is in the queue" "$(wc -l < "$work/reserving-positions")" \
  "$(wc -l < "$work/reserving-users")"
check "every reservation's user was admitted" \
  "$(awk -F'\t' -v a="${admitted:-0}" '$2 > a' "$work/reserving-positions" | wc -l)" 0

# Queue order, measured over each user's first reservation, in the order they were made: a hold expires HOLD_TTL_S
# after its reserve. A row created by a late or missing event may have no expiry yet: it can't be placed, so it is
# left out.
psql "SELECT user_id, (extract(epoch FROM min(expires_at)) * 1000)::bigint - $hold_ttl_s * 1000 FROM reservation
  WHERE expires_at IS NOT NULL GROUP BY user_id" | tr ' ' '\t' | by_user > "$work/reservations" # user<TAB>reservedAtMs
join -t $'\t' "$work/reservations" "$work/positions" | sort -t $'\t' -k2,2n -k3,3n \
  > "$work/ordered" # user<TAB>reservedAtMs<TAB>position
check "every first reservation is ordered by its user's position" "$(wc -l < "$work/ordered")" \
  "$(wc -l < "$work/reservations")"
check "there are reservations to order" "$([ -s "$work/ordered" ] && echo yes)" yes
head -n "$sale_stock" "$work/ordered" > "$work/first"
tolerance=$((3 * admit_per_sec))
worst="$(awk -F'\t' '{ if (NR > 1 && max - $3 > worst) worst = max - $3; if ($3 > max) max = $3 }
  END { print worst + 0 }' "$work/first")"
echo "     first $(wc -l < "$work/first") users' reservations: at most $worst positions out of order" \
  "(tolerance $tolerance)"
if [ "${MEASURED_ORDER:-judge}" = report ]; then
  echo "     (reported, not judged: MEASURED_ORDER=report)"
else
  check "queue order holds within the delay of polling" "$([ "$worst" -le "$tolerance" ] && echo yes)" yes
fi

# No event went to the DLQ: its end offsets, summed over partitions, count every message it ever held.
dlq="$(docker compose exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server localhost:9092 \
  --topic flash-sale.orders.dlq 2>/dev/null | tr -d '\r' | awk -F: '{ n += $3 } END { print NR ? n : "unreadable" }')"
check "the DLQ is empty" "$dlq" 0

# Redis and Postgres agree, once the consumer has caught up (up to 60 s).
record=1
for attempt in $(seq 1 12); do
  SALE_STOCK="$sale_stock" scripts/check-record.sh --events > "$work/record" 2>&1 && { record=0; break; }
  sleep 5
done
cat "$work/record"
[ "$record" = 0 ] || failed=1

exit "$failed"
