#!/usr/bin/env bash
# Checks the Prometheus config and alert rules, and runs the alert unit tests (observability/alerts.test.yml), with
# promtool from the pinned Prometheus image; no stack needed. Then checks every alert names a runbook section that
# exists in docs/RUNBOOK.md. Run from the repo root. Exit status: 0 when all pass.
set -uo pipefail

image="$(sed -n 's/^ *image: \(prom\/prometheus:.*\)$/\1/p' docker-compose.yml)"
promtool() {
  docker run --rm --entrypoint promtool -v "$PWD/observability:/o:ro" -w /o "$image" "$@"
}
failed=0
promtool check rules alerts.yml || failed=1
# The config names the rules where the container mounts them; check it with the rules beside it instead.
sed 's#/etc/prometheus/alerts.yml#alerts.yml#' observability/prometheus.yml \
  | docker run --rm -i --entrypoint sh -v "$PWD/observability:/o:ro" -w /o "$image" \
    -c 'cat > /tmp/prometheus.yml && cp alerts.yml /tmp/ && promtool check config /tmp/prometheus.yml' || failed=1
promtool test rules alerts.test.yml || failed=1
# Every alert names a runbook section that exists (CLAUDE.md, Conventions): a heading's anchor is its text in lower
# case, spaces as hyphens, other punctuation dropped.
anchors="$(sed -n 's/^## //p' docs/RUNBOOK.md | tr 'A-Z' 'a-z' | sed 's/[^a-z0-9 -]//g; s/ /-/g')"
for want in $(sed -n 's/^ *runbook_url: docs\/RUNBOOK.md#//p' observability/alerts.yml | sort -u); do
  grep -qx -- "$want" <<< "$anchors" || { echo "NO   runbook section #$want does not exist"; failed=1; }
done
missing="$(grep -c 'alert:' observability/alerts.yml) $(grep -c 'runbook_url:' observability/alerts.yml)"
[ "${missing% *}" = "${missing#* }" ] || { echo "NO   an alert has no runbook_url ($missing)"; failed=1; }
exit "$failed"
