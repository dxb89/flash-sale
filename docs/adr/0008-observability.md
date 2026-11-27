# 8. Observability: Prometheus and Grafana, the edge from its own log, trace ids without a tracing server

Date: 2026-11-27
Status: Accepted

## Context

`SPEC.md` (M8) asks for Micrometer metrics (queue depth, admitted rate, reserve outcomes, stock, consumer lag, DLQ
count), Prometheus and Grafana with a provisioned dashboard, and a chaos script. `CLAUDE.md` asks that every periodic
job alert when it goes stale, with each alert naming its runbook section. The end-of-M6 audit left F9 open: alerts on
bursts of 401 and 429 and on any DLQ message, and a trace id across the services and Kafka. The user decided the open
points on 2026-11-27.

## Decision

- **Reaching the dashboard:** Grafana publishes on 127.0.0.1 only (`GRAFANA_PORT`, 3000), with an anonymous read-only
  viewer and an admin login (`GRAFANA_ADMIN_PASSWORD`). Prometheus stays internal. The rule "only the gateway
  publishes a port" becomes "the gateway, and Grafana on localhost".
- **Metrics from the services:** each serves `/actuator/prometheus`, which the gateway doesn't route. Prometheus finds
  every replica through Docker's DNS, so scaled replicas are scraped without a list. Gauges over shared state (the
  queue, the stock) are read from Redis at each scrape. They read NaN, never a stale number, when Redis is down.
- **Metrics from the edge:** nginx sends a second access log over syslog (UDP, so a lost line costs a sample, never a
  blocked worker) to prometheus-nginxlog-exporter. Routes are mapped to fixed names in nginx, so a client can't create
  metric labels. The exporter's image holds only its binary, so it has no healthcheck: Prometheus's `up` watches it.
  1.11.0 is published per architecture only, so the lab pins the amd64 build.
- **Alerts:** Prometheus rules only, no Alertmanager: the lab has no one to page, and firing alerts show in Prometheus
  and Grafana. Each rule has a promtool unit test (`observability/alerts.test.yml`): a series that fires it and one
  that doesn't.
- **Tracing:** Micrometer Tracing with the Brave bridge and W3C propagation. Trace ids go in every log line, in the
  `traceparent` header from sale-api to order-service, and in Kafka record headers. Spans aren't exported. The JDK
  `HttpClient` that sale-api uses isn't instrumented, so its adapter writes the header itself. An event republished
  from `sale:retry` starts a new trace.
- **Chaos load:** the chaos run uses the design target's stock with slow admission (`SALE_STOCK=10000`,
  `ADMIT_PER_SEC=50`), so units keep selling while each action happens.
- **Dependency scan:** Trivy over every image the stack runs, instead of OWASP dependency-check, which needs an NVD
  API key from version 13. On the first scan:
  - the services' Kafka compression libraries (lz4-java, snappy-java) were pinned past their HIGH findings in the
    parent pom;
  - the gateway moved to nginx 1.30, the stable line, from the ended 1.27;
  - the user accepted the findings in images already on their newest tag until upstream rebuilds them, rescanned at
    each audit: Postgres, Redis, Grafana, Prometheus, k6, and the log exporter, whose old Go is reachable only from
    the Compose network.
- **Overload:** the gateway caps each waiting-room and sale-api replica at `GATEWAY_MAX_CONNS` requests in flight
  (nginx `max_conns`, 256), answering 503 past it. A replica restarted after an outage then takes the backlog of
  retrying users a slice at a time. Without the cap, waiting-room took all of it at once and ran out of memory, five
  times per replica in the chaos run.
- **Grafana makes no downloads:** plugin preinstall and auto-update are off. Grafana 13 otherwise fetches unpinned
  plugins from grafana.com while the stack runs, and in the load test that took most of a core during the
  sell-out.

## Consequences

- Dashboards take the max across replicas for shared gauges: every replica reports the same value.
- The gateway drops a client's `traceparent` (end-of-M8 audit, G4), so a client can't choose the trace ids its
  requests are logged under; a trace starts at the first service.
- The exporter's amd64 pin must change on an arm machine.
