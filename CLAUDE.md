# CLAUDE.md — Flash Sale

A flash sale system that sells a fixed stock (design target: 10K units to 10M users; lab default: 100 units to
~10,000 virtual users) with no oversell and strict first-come, first-served order. Java 21 and Spring Boot 4.2
(virtual threads on) in a Maven multi-module build: `waiting-room`, `sale-api`, `order-service`, plus `common`.
Redis decides who wins (Lua scripts), Kafka carries the result, Postgres 16 (Flyway) records it; Nginx is the only
exposed edge. Runs as a home lab on Docker Compose that imitates production.

Read before working: `SPEC.md` (the request: requirements, APIs, Redis keys and Lua scripts, milestones and their
checks), `docs/STATUS.md` (milestone progress, verified checks, open items, pending decisions), `GLOSSARY.md` (the
domain words: use them in code, tests and docs). Also: `README.md` (running the lab), `docs/adr/` (why things are
the way they are), `docs/RUNBOOK.md` (recovering from outages), `docs/SECURITY.md` (security classes and audits).
`docs/STATUS.md` and `GLOSSARY.md` start in M1; the others the first time they have something to hold.
This file holds rules only; history and status live in `docs/`.

## Commands

```bash
./mvnw verify                                   # unit + Testcontainers tests (real Redis, Postgres, Kafka)
./mvnw -pl sale-api -am verify                  # one module and what it depends on
docker compose up --build -d                    # the full stack; rebuild after code changes
docker compose up -d --scale sale-api=3 --scale waiting-room=2 --scale order-service=2
loadtest/run.sh                                 # the load test: fresh stack, k6 journey, then every check (from M7)
loadtest/check-invariants.sh                    # post-run: paid <= SALE_STOCK, one hold per user, FCFS order
loadtest/chaos.sh                               # the load test with redis, sale-api and postgres failing (from M8)
scripts/check-alerts.sh                         # the alert rules: promtool checks and unit tests, runbook links
```

Verify a change on the Compose stack with the scaled replicas first (that is the stack closest to production);
`./mvnw verify` alone is second.

**Milestones run in order** (`SPEC.md`, Milestones): one per branch, using its prompt. A milestone is done when its
Check passes on a fresh `docker compose up --build`; record the result and the numbers in `docs/STATUS.md` before
starting the next.

**Tests prove the change:** a bug fix starts with a test that reproduces the bug and fails; new behaviour gets a
test that fails without the change (check it: revert the fix, run the test, restore). A refactor keeps the existing
tests green without editing their assertions; that's its proof only if they cover it: break the refactored code on
purpose and see a test fail, and if none does, first add a test pinning today's behaviour. Then run the full suite.

## Layout [grows]

- `common`: the one owner of every value two services must agree on: token signing and verification, event records,
  Redis key names, topic names. Services import these; they never spell a key or topic name themselves. It also
  holds event delivery (publish, the `sale:retry` fallback, republish), the one rule every producer follows.
- Each service's composition root is its Spring `@Configuration` classes; Lua scripts are beans there, loaded through
  `LuaScripts.load` in `common` (read once at startup: a script read per call deadlocked virtual threads under load).
- Values every layer uses (a service returns them, a port speaks them) live in a service's `domain` package, which
  depends on no layer.
- `order-service` runs four jobs in one deployable: the Kafka consumer, the sweeper, the reconciler and the mock
  payment provider.
- `gateway/`: `nginx.conf` and the static sale page.
- `observability/`: Prometheus's config and alert rules (with their promtool tests), the gateway log exporter's
  config, Grafana's provisioning and dashboard.
- Flyway migrations: `order-service/src/main/resources/db/migration` (the service that owns the database ships its
  schema).

## Invariants: do not break these [grows]

1. **No oversell:** `sale:stock + active holds + paid = SALE_STOCK` at every moment, and `sale:stock >= 0`. Only the
   three Lua scripts (reserve, release, pay confirm; `SPEC.md`, Data model) touch `sale:stock`, `sale:hold:*`,
   `sale:holds` and `sale:paid:*`; the check-and-decrement never happens in Java. Outside the scripts, only the
   startup preload writes `sale:stock`, and only if it is unset (`SET NX`). Postgres has a backstop rejecting a
   paid order past `SALE_STOCK`. Redis runs with `appendfsync always`, so a restart cannot lose a reserve and hand
   its unit out twice.
2. **A unit returns to stock at most once:** the `ZREM` from `sale:holds` is the gate in the release script, so a
   double release, a sweeper racing payment, or a hold whose key already expired by TTL cannot inflate stock.
3. **First come, first served:** queue position comes from `INCR wr:seq` and is kept in `wr:users`, so a rejoin keeps
   it. `wr:admitted` only moves forward, at most `ADMIT_PER_SEC` per step, capped at `wr:seq`, advanced only by the
   instance holding `wr:tick` (`SET NX PX`). Admission is by position, never by arrival at the service.
4. **One reservation per user, every call safe to retry:** a reserve retried with the same `Idempotency-Key` gets
   its original 201 (`sale:idem:*`, checked inside the reserve script); another reserve gets the existing hold with
   409 `already_reserved`; `sale:paid:{userId}` blocks reserving again; payment calls the provider with an
   idempotency key per reservation; Postgres allows one `paid` reservation per user and one order per reservation.
5. **The user is who the token says:** only `POST /queue/join` reads `X-User-Id`; everything after takes the userId
   from the verified token's `sub`. Reserve and pay check the access token at Nginx (`auth_request`) and again in
   the service through `common`; a request without a valid one is rejected before any Redis call.
6. **Redis is authoritative during the sale; Postgres is the durable record.** Every consumer is idempotent and
   order-tolerant: one transaction per event inserts into `processed_events` (`ON CONFLICT DO NOTHING`; nothing
   inserted → duplicate, skip), applies only valid transitions (`reserved → paid`, `reserved → released`) and ignores
   stale ones. Offsets commit after the transaction commits. Postgres unreachable → retried until it is back (the
   consumer pauses, Kafka holds the backlog, the user flow keeps working); an undecodable event or the backstop →
   straight to the DLQ; anything else → three retries with backoff, then the DLQ. Every DLQ send is counted.
7. **Most traffic stops before the stock gate** (N3): Nginx caches `GET /sale` for 1 s and rate limits; once the
   stock gate says sold out, each Sale API instance sets a local sold-out flag for 1 s and answers without running
   the stock gate (a replay still gets its original 201).
8. **Lab numbers are config, never code:** stock, rates and TTLs come from `SALE_STOCK`, `ADMIT_PER_SEC`,
   `HOLD_TTL_S`, `ACCESS_TTL_S`; the design must hold at 10K units and 10M users.
9. **Test doubles mirror the real adapter's semantics:** the mock payment provider sits behind the same interface a
   real provider would implement (idempotency keys, delay, failure, ambiguous results via the webhook).
10. **Applied Flyway migrations are never edited;** schema and event changes expand first and contract later (old
    and new code run side by side while replicas roll).

## Layered architecture

```
entry points    controllers, Kafka listeners, schedulers: parse, call one service, shape the response
composition     Spring @Configuration: the only place that picks adapters and wires services
services        business rules and authorisation
ports           the interfaces services use, in the services' own types
adapters        Redis (Lua), Kafka, Postgres, payment provider: implement a port; I/O only
domain (pure)   records, validation, events, token logic; config properties, metrics names
```

- Dependencies point down only. An ArchUnit test enforces the package rules; when it fails, move the code, keep the
  rule.
- Business rules and authorisation live in services; a controller calls one public service method. A new external
  system is a port + an adapter (+ its test double), wired in the composition root.

## Design principles

KISS, DRY, YAGNI, SOLID, separation of concerns and the Law of Demeter, with this project's rulings. **When these
don't settle a case, or two of them conflict, or `SPEC.md` is ambiguous, stop and ask the user: give the options,
the trade-off and your recommendation.** Record the answer under "Rulings".

- **Separation of concerns:** a controller checks shapes, a service decides, an adapter does I/O. Within a class, keep
  deciding apart from I/O: methods read "load, decide, write", with the deciding in pure functions tested directly.
  Keep mechanism apart from policy (the runner retries, the handler decides).
- **Dependency inversion:** ports speak the service's types, never an adapter's (no `RedisTemplate`, `ConsumerRecord`
  or JPA entity in a service signature); a service takes the narrowest port that covers it.
- **KISS beats DRY, except for rules.** Merge duplicated code when it is a rule that must change everywhere at once.
  Code that only looks alike stays duplicated if sharing it needs parameters or flags. List deliberate duplications
  under Rulings so nobody "fixes" them.
- **YAGNI:** nothing without a caller today; the out-of-scope list in `SPEC.md` stays out. Dead code a change creates
  goes in the same change; pre-existing dead code gets mentioned and removed in its own commit after the user agrees.
  Public interfaces (HTTP routes, event types, env vars, Redis keys): ask first.
- **Deep modules:** judge a module by what it hides against how wide its interface is, never by its length. Split by
  job (its own rules and state), never because a file is long. No pass-through layers.
- **Law of Demeter for behaviour, not data:** call the collaborators you were given, never theirs.
- **Degrade, don't fail:** every dependency or slow step has an answer for when it's down or over budget (Kafka down →
  `sale:retry`; Postgres down → backlog in Kafka); only stock decisions and token checks fail closed.
- **Validate at the boundary**; code past it trusts its input. Untyped input (headers, token claims, Kafka messages,
  webhook bodies) goes through a validator into a record, never a cast.
- **Time is injected** (`java.time.Clock`), never read from `System.currentTimeMillis()` in a service; the Lua scripts
  receive `nowMs` as an argument.
- **Production practice, not demo code:** write and design as experienced teams do in production, sized to the
  design target in `SPEC.md`. For a design choice or a familiar pattern (Lua atomicity, Kafka delivery semantics,
  migrations, retries, tokens), say in one line what that common practice is; where this repo does otherwise, say why
  (a Ruling, the lab, a `shortcut:` comment naming its limit and when to upgrade). Reviews check the same thing. Where
  common practice and a Ruling here disagree, the Ruling stands, or ask the user.
- **Installed skills** (`.claude/settings.json`: ponytail, mattpocock-skills, andrej-karpathy-skills) apply where this
  file is silent; where they differ, this file wins. `ponytail-review` and `mattpocock-skills:code-review` run the
  review loop (Conventions), `mattpocock-skills:tdd` drives new behaviour test-first, `karpathy-guidelines` keeps
  changes surgical. The deliberate duplications and the Rulings are decisions, not findings.

### Rulings [grows]

- 2026-11-26: events are published right after the Redis call, not through a transactional outbox: Redis is not a
  transactional store an outbox could share, and `SPEC.md` takes this lab simplification. A failed publish goes to
  the Redis list `sale:retry`; the reconciler repairs any remaining gap.
- 2026-11-26: the defaults in `SPEC.md`, Open decisions hold (10 min hold, 300 admitted/s, one unit per user, mock
  payment provider, no Redis stock sharding until the load test shows Redis is the bottleneck).
- 2026-11-26: Dockerfiles, poms, `application.yml` and health tests stay one per service (each deployable builds
  and changes on its own; sharing them needs parameters). Deliberate duplication, not a finding.
- 2026-11-26: the queue token lifetime is a fixed 24 h (`QueueService.QUEUE_TOKEN_TTL`), not an env var: no lab run
  tunes it, and it outlives the longest wait at the design target (10M users at 300 admitted/s, about 9.3 h).
  Invariant 8 covers the numbers the lab tunes.
- 2026-11-26: a Lua script returning a list is a raw `RedisScript<List>` (Spring names a script's result type by
  `Class`), confined to its adapter and config bean; the adapter checks each element with `instanceof`. An exception
  to "no raw types", not a finding.
- 2026-11-27: N5 latency is judged at the gateway (`$request_time`, `loadtest/edge-latency.sh`); k6's thresholds are
  the client's view, reported, since k6 shares the lab machine and adds its own delay (ADR 0007).
- 2026-11-27: "queue order matches reservation order" (SPEC.md, M7) is checked exactly for admission and within the
  polling lag (3 x `ADMIT_PER_SEC` positions) for reservation order: users learn of admission by polling (ADR 0007).

## Security

**Every commit** is checked against the classes in `docs/SECURITY.md` that its diff touches, named on its "Verified:"
line. **A full audit** (every class, the whole repo, the scans; method in `docs/SECURITY.md`) runs at the end of M6,
when the edge is first exposed, and at the end of M8. A review reports every class it checked, "checked, nothing
found" for a clean one, so coverage is visible.

## Conventions

- **Errors:** business errors are domain types with a code and no HTTP (`SoldOut`, `AlreadyReserved`, `HoldExpired`,
  `PaymentFailed`); one `@RestControllerAdvice` maps them to the statuses in `SPEC.md`. Pipeline errors split into
  permanent (straight to the DLQ) and transient (retried).
- **Every fallback or skipped step is counted and logged at warning level** (a publish that went to `sale:retry`, a
  stale event ignored, a drift the reconciler repaired). Metrics are labelled by route template and outcome, never by
  user or reservation id. Every periodic job (admitter, sweeper, reconciler, retry republisher) exports when it last
  completed, and from M8 an alert fires when that's older than its period allows.
- **Every alert names its runbook section** (a `runbook_url` annotation pointing into `docs/RUNBOOK.md`).
- **Config:** every setting an environment variable with its default in `application.yml`, bound to a
  `@ConfigurationProperties` record and documented in the README. Secrets are hidden from the record's `toString`.
- **Types:** records for values and events; no raw types, no unchecked casts; `null` only at a boundary.
- **Where a change is documented:** behaviour or config → `README.md`; a decision and why → a new record in
  `docs/adr/`; something verified or found open → `docs/STATUS.md`; a recovery path → `docs/RUNBOOK.md`; load results
  → `loadtest/RESULTS.md`; chaos results → `docs/CHAOS.md`; a domain word's meaning → `GLOSSARY.md`, proposed to the
  user first.
- **Keep the docs current, every change:** before committing, check every doc the change could have made stale (all
  Markdown, plus comments, config comments, script headers) and fix it in the same commit.
- **ADRs are history:** add a new record, don't rewrite old ones (only their Status line and corrections of facts
  they got wrong).
- **Changes to this file and to `SPEC.md` need the user's review:** show the diff and wait for an explicit yes.
- **Test names state the behaviour** (`aSecondReserveReturnsTheExistingHold`), so a failure explains itself.
- **Commit messages** say what changed, why, and a "Verified:" line with what actually ran (suites, the milestone
  Check, a reproduction, the reviews and what each caught, the docs checked). Images changed → commit after the
  Check passes on the rebuilt stack.
- **Reviews for code commits, before main** (docs-only commits skip them, but wait for the user: show the diff and
  commit only after their yes): code changes are committed on a branch (`git switch -c <milestone-or-topic>`), never
  on main. `ponytail-review` runs on the uncommitted change, its findings fixed or answered before committing; after
  committing, `mattpocock-skills:code-review` against main (this file is the standard; the spec is `SPEC.md` and the
  milestone prompt). Until it merges, the branch's commit is a draft: fix each finding *in* it (`git commit --amend`;
  several commits: `git reset --soft main`, commit again) and rewrite its message so every claim is true for the code
  as it now is: run again what its "Verified:" line names, then review the amended commit the same way, until a
  `code-review` finds nothing left to fix (judgement calls the user chooses to keep count as nothing left). Only then
  merge it (`git merge --ff-only <topic>`): main holds reviewed code only.
- **Commit messages are true.** A commit on main is never rewritten: a message found wrong later is corrected by a
  new commit that names it and says what was wrong.

## Tests [grows]

Where a test goes follows the seams below; ask before testing at a new kind of seam.

- **The stock gate is tested against real Redis** (Testcontainers): the Lua scripts are the thing under test.
  Postgres and Kafka are real in tests too; only the payment provider has a double.
- **Concurrency tests run many iterations and assert exact counts** (5,000 reserves at 100 units → exactly 100
  successes and stock 0, repeated). From M4, every test that touches stock ends by asserting
  `stock + active holds + paid = SALE_STOCK`.
- **A test that exposes a design problem stays as it is:** stop and explain the problem to the user; assertions
  change only with their agreement.
- **Races and time are deterministic:** inject a `Clock`, pass `nowMs` to the scripts, and wrap a collaborator so the
  competing step runs at the right moment (sweeper vs payment, a consumer killed mid-batch).
- **Service behaviour** is asserted through the service's public methods, through the port when the effect is only
  visible there.
- **Config and structure** are static tests: ArchUnit layers, the Compose file (only the gateway publishes a port,
  and Grafana on 127.0.0.1; every service has a memory limit, and a healthcheck unless its image has nothing to run
  one with), every config property documented in the README.
- **Alert rules** are unit-tested with promtool (`observability/alerts.test.yml`): each alert fires on a series that
  should fire it and stays quiet on one that shouldn't.
- **Stack tests and load runs** accept every legitimate ordering of concurrent paths and check the final state with
  the invariant check script. Keep the full output of a failing run.
- **Judge a run by the exit code and the failing test's name.**
