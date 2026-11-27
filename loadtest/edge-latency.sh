#!/usr/bin/env bash
# N5 latency (SPEC.md), judged at the edge: the gateway's own time per request ($request_time in its access log,
# from the first byte read to the last written), per route, over a load run. The warm-up's requests (?phase=warmup)
# are left out. p99 under 100 ms for the reads (GET /sale, GET /queue/status) and under 300 ms for reserve. k6's own
# thresholds also count the time k6 takes to send and read on a shared machine; RESULTS.md reports both.
# Run from the repo root after a load run, before the stack is restarted. Exit status: 0 when every p99 holds.
set -uo pipefail

failed=0
times="$(mktemp)"
trap 'rm -f "$times"' EXIT
# A line: addr [time zone] "METHOD /path?query HTTP/1.1" status bytes request_time cache=...
# Access lines only: they end in cache=..., and error lines quote a request too.
docker compose logs --no-log-prefix gateway 2>/dev/null | awk '
  $NF !~ /^cache=/ { next }
  { uri = ""; for (i = 1; i <= NF; i++) if ($i ~ /^"(GET|POST)$/) { uri = $(i + 1); break } }
  uri == "" || uri ~ /phase=warmup/ { next }
  { split(uri, part, "?"); print $(NF - 1), part[1] }' > "$times"

route() { # path, limit in ms
  awk -v r="$1" '$2 == r { print $1 * 1000 }' "$times" | sort -n | awk -v r="$1" -v limit="$2" '
    { a[NR] = $1 }
    END {
      if (NR == 0) { printf "NO   %-14s no requests\n", r; exit 1 }
      p99 = a[int(NR * 0.99) + 1]
      printf "%s  %-14s p99 %4d ms (limit %d)  p50 %d ms, max %d ms, %d requests\n",
        (p99 < limit ? "yes" : "NO "), r, p99, limit, a[int(NR * 0.5) + 1], a[NR], NR
      exit(p99 < limit ? 0 : 1)
    }' || failed=1
}
route /sale 100
route /queue/status 100
route /sale/reserve 300

exit "$failed"
