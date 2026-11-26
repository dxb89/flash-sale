# 1. Spring Boot 4.2 instead of 3.x

Date: 2026-11-26
Status: Accepted

## Context

`SPEC.md` named Spring Boot 3.x. When M1 started, the newest 3.x release was 3.5.16, and the 3.5 line was past its
open-source support, so it gets no more free security fixes. The current line is 4.x (4.2.0). The project had no
code yet.

## Decision

Build on Spring Boot 4.2. `SPEC.md` and `CLAUDE.md` say 4.2.

## Consequences

- Nothing to migrate: the switch happened before any code existed.
- Boot 4 splits starters into smaller modules: the web starter is `spring-boot-starter-webmvc`, and some test classes
  moved package (`LocalServerPort` is in `org.springframework.boot.test.web.server`). Examples written for Boot 3
  need checking against 4.2.
- Everything the spec relies on (virtual threads, Actuator, Spring Kafka, Spring Data Redis, Flyway, Testcontainers)
  is available on 4.2.
