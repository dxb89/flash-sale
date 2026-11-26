# Security

The classes every commit is checked against, the scans, and how to run a full audit. Rules for when each runs live in `CLAUDE.md` (Security).

## Classes

1. **Authentication:** HMAC-SHA256 only, compared in constant time; `typ`, `sub` and `exp` required and checked; a queue
   token never works as an access token. `WR_SECRET` has no default outside the lab profile.
2. **Access control:** reserve and pay need a valid access token at Nginx and in the service; the userId comes from
   the token's `sub` (`CLAUDE.md`, Invariant 5). `/internal/*` and `/webhooks/*` are not routed by the gateway.
3. **Resource exhaustion:** `limit_req` at the edge, request size limits, timeouts on every outbound call (Redis,
   Kafka, Postgres, payment), bounded retries, bounded `sale:retry` processing.
4. **SQL injection:** every value a bound parameter; static SQL written out whole as one literal statement.
5. **Integrity:** only the services publish to `flash-sale.orders`; consumers validate the event shape and act on the
   stored state, not on what the event claims; JSON only, no Java native deserialization. The payment webhook is
   authenticated before it changes anything.
6. **Secrets and failing safe:** no secrets or tokens in logs, errors or traces; generic error bodies; every error path
   fails closed or degrades visibly, never open by accident.
7. **Hardening:** Java services run as a non-root user; only the gateway publishes a host port; memory limits set.
8. **Supply chain:** images pinned by version (`redis:7.x.y`, `postgres:16.x`, `nginx:1.27.x`, `apache/kafka:3.x.y`),
   the Maven wrapper and plugin versions pinned in the parent pom.
9. **Cryptography:** reservation ids, event ids and token nonces from `SecureRandom` (`UUID.randomUUID()`); the HMAC
   key at least 256 bits.
10. **Logging and alerting:** bursts of 401/429 and any DLQ message are alerted on; a trace id travels across services
    and in Kafka headers.

## Scans

Run with every audit and whenever the parent pom's versions change; results to `docs/STATUS.md`: `./mvnw org.owasp:dependency-check-maven:check`, and
`gitleaks` over the whole history (false positives in `.gitleaksignore`, each with its reason).

## How to run an audit

Start with a design pass (who can reach which endpoint, the path a token and a userId take,
do the invariants still hold for what changed since the last audit?), then the classes one by one. Reproduce a finding
where it's cheap and verify the fix the same way. Rank findings by who can trigger them (anyone, an admitted user,
only a compromised service) and what they cost (oversell, unfair order, availability, money). Each finding: what it is,
