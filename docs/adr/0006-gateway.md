# 6. The gateway: unprivileged Nginx, the token checked at the edge, a cache that ignores the query string

Date: 2026-11-27
Status: Accepted; the fixed bursts corrected by ADR 0007 (they cap one IP per millisecond at any rate); the image
moved to nginx 1.30 in M8 (ADR 0008)

## Context

`SPEC.md` (M6) asks for an Nginx edge on `nginx:1.27` that serves the sale page, proxies the queue and sale routes,
caches `GET /sale` for 1 s, rate limits per IP and checks access tokens with `auth_request`. Each service also checks
the token again. The user decided the open points on 2026-11-27: the image, configurable limits, the host port and
binding, and the findings of the end-of-M6 audit.

## Decision

- **Image:** `nginxinc/nginx-unprivileged:1.27.5-alpine`: nginx 1.27.5 running as uid 101 (docs/SECURITY.md, class
  7). Its entrypoint fills `gateway/default.conf.template` from `GATEWAY_RATE_*`. Upstreams use `resolve` with
  Docker's DNS, so scaled or replaced replicas are reached without a restart.
- **Token at the edge:** reserve and pay pass `auth_request /_verify`, a GET to waiting-room's `/internal/verify`. A
  location with its own `proxy_set_header` lines inherits none from the server, so `/_verify` sets the connection
  header itself, and the upstreams are named like the services: nginx sends an upstream's name as Host, and Tomcat
  rejects an underscore.
- **Cache:** 1 s on `GET /sale`, keyed on the path alone (F1 of the audit: a query string bypassed it), one fill at a
  time (`proxy_cache_lock`), and the last view while sale-api is down. nginx counts the validity in whole seconds,
  so a view can be up to 2 s old.
- **Limits:** per IP, the rates from env vars (M7's single-IP load test raises them); the bursts fixed, since they
  shape a limit rather than set it.
- **Exposure:** only the gateway publishes a port, on `GATEWAY_BIND` (127.0.0.1 by default) and `GATEWAY_PORT` (8080
  by default; 8080 was taken on the lab machine). `/internal/*`, `/webhooks/*` and `/actuator/*` are not routed.
- **Headers:** `gateway/security-headers.conf` is included in every location with its own `add_header`, because nginx
  drops the server's headers there.

## Consequences

- There is no TLS at the edge (accepted for the lab; production terminates TLS here).
- A stale view while sale-api is down is only logged (`cache=STALE`) until the gateway exports metrics (M8).
- nginx's own errors are JSON in the services' shape; errors the services answer pass through unchanged.
