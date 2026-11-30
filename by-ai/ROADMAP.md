# Roadmap

## In Progress

- [007-review-feedback](plans/007-review-feedback.md) · status: in progress · stage: 0 · step: batch A · updated: 2026-11-28 · note: owner review comments on experiment/tier-1-finist (Flyway, permission sets, messages at the throw site, paging, authorizer at service entry, endpoints, workers)
- [008-instants-at-boundary](plans/008-instants-at-boundary.md) · status: done · stage: 0 · step: review · updated: 2026-11-28 · note: UTC instants only on the wire, dated opening-hours spans, closures dropped (experiment/tier-1-finist-time)

## Backlog

- [001-tier-1](plans/001-tier-1.md) · status: backlog · stage: 0 · step: wi-w1-ktor-scaffold · updated: 2026-11-26 · note: Tier 1 core of the branch booking system (domain, confirm, outbox, SSE, auth, Compose, oha)
- 005-pii-retention-cleanup · status: backlog · stage: 0 · step: not started, no plan file yet · updated: 2026-11-27 · note: later cleanup of personal data retention: customer.email, outbox payload, audit.who (decided in plan 004 Q8)
- 006-authz-permission-keys-at-volume · status: backlog · stage: 0 · step: not started, no plan file yet · updated: 2026-11-28 · note: authz tables use text natural keys (`booking:confirm`) copied into operation and grant rows; wide keys and indexes, no ON UPDATE CASCADE and no format CHECK do not scale to many or tenant-defined permissions; use surrogate keys or a CHECK plus cascade

## Blocked

## Done

- [004-finist-architecture](plans/004-finist-architecture.md) · status: done · stage: 9 · step: implemented on experiment/tier-1-finist (not landed; experiment branches never land) · updated: 2026-11-27 · note: Tier 1 on the finist-agent architecture (one booking module, repositories, ModulithException, Access verbs, Konsist, TestBalloon/Stove)
