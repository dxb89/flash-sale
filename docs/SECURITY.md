# Security

The classes every commit is checked against, the scans, and how to run a full audit. Rules for when each runs live in
`CLAUDE.md` (Security).

## Classes

1. **Authentication:** HMAC-SHA256 only, compared in constant time; `typ`, `sub` and `exp` required and checked; a queue
   token never works as an access token. `WR_SECRET` has no default outside the lab profile. Payment webhooks carry
   an HMAC-SHA256 signature of the body (`PAYMENT_WEBHOOK_SECRET`, no default outside the lab), checked in constant
   time before anything is read.
2. **Access control:** reserve and pay need a valid access token at Nginx and in the service; the userId comes from
   the token's `sub` (`CLAUDE.md`, Invariant 5); sale-api forwards the token to order-service, which verifies it
   again. `/internal/*` and `/webhooks/*` are not routed by the gateway.
3. **Resource exhaustion:** `limit_req` at the edge, request size limits, timeouts on every outbound call (Redis,
   Kafka, Postgres, payment), bounded retries, bounded `sale:retry` processing.
4. **SQL injection:** every value a bound parameter; static SQL written out whole as one literal statement.
5. **Integrity:** only the services publish to `flash-sale.orders`; consumers validate the event shape and act on the
   stored state, not on what the event claims; JSON only, no Java native deserialization. The payment webhook is
   authenticated before it changes anything.
6. **Secrets and failing safe:** no secrets or tokens in logs, errors or traces; generic error bodies; every error path
   fails closed or degrades visibly, never open by accident.
7. **Hardening:** Java services, the gateway and the observability services run as a non-root user; only the gateway
   publishes a host port, and Grafana one on 127.0.0.1; memory limits set; actuator exposes only health and the
   metrics, and the gateway routes neither.
8. **Supply chain:** images pinned by version (`redis:7.x.y`, `postgres:16.x`, `nginx-unprivileged:1.30.x`,
   `apache/kafka:3.x.y`, `eclipse-temurin:21.x`, `prom/prometheus:v3.x.y`, `grafana/grafana:13.x.y`,
   `prometheus-nginxlog-exporter:v1.x.y`, `grafana/k6:2.x.y`), the Maven wrapper by checksum, plugin and scanner
   versions pinned in the parent pom or named with their version on the command line.
9. **Cryptography:** reservation ids, event ids and token nonces from `SecureRandom` (`UUID.randomUUID()`); the token
   and webhook HMAC keys at least 256 bits.
10. **Logging and alerting:** bursts of 401/429 and any DLQ message are alerted on; a trace id travels across services
    and in Kafka headers.

## Scans

Run with every audit and whenever the parent pom's versions change; results go to `docs/STATUS.md`:

- Trivy (`aquasec/trivy:<version>`, the version written out; class 8) over every image the stack runs, ours with the
  services' jars and dependencies in them, and the third-party ones: `trivy image --scanners vuln <image>`. A finding
  with a CVSS score of 7 or more is fixed or answered before the audit closes. (OWASP dependency-check needs an NVD
  API key from version 13; Trivy needs none, and also covers the images' OS packages.)
- `gitleaks` over the whole history; each false positive goes in `.gitleaksignore` with its reason.

## How to run an audit

1. **Design pass:** who can reach which endpoint (the gateway's routes against every service's routes), the path a
   token and a userId take from join to payment, and whether the invariants in `CLAUDE.md` still hold for everything
   changed since the last audit.
2. **The classes one by one**, over the whole repo, then the scans.
3. **Each finding:** what it is; who can trigger it (anyone, an admitted user, only a compromised service) and how;
   what it costs (oversell, unfair order, availability, money, a leaked secret); the fix; and the test that proves
   the fix. Reproduce a finding where it's cheap, and verify the fix the same way.
4. **Rank** findings by who can trigger them, then by cost. Fix the ones anyone or an admitted user can trigger before
   the milestone closes; the rest get the user's decision.
5. **Record** the audit in `docs/STATUS.md`: date, commit, every class with its result ("checked, nothing found" for a
   clean one, so coverage is visible), the scan results, and each finding with its status.
